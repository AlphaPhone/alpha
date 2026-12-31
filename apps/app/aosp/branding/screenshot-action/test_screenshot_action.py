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
            'ReferenceScreenshotModule.java',
            'ScreenshotController.kt',
            'ActionExecutor.kt',
            'ScreenshotSavedResult.kt',
        ]:
            self.assertTrue(any(p.endswith('/' + required) for p in preserved), required)
        for name, addition in {
            'ScreenshotData.kt': (
                '    class AlphaDraft(val at: Long, val sourcePackage: String, val stillCurrent: suspend () -> Boolean)\n'
                '    var alphaDraft: AlphaDraft? = null\n\n'
            ),
            'ScreenshotActionsController.kt': '        fun isCurrentScreenshot(): Boolean = screenshotId == currentScreenshotId\n\n',
        }.items():
            path = SYSUI + 'src/com/android/systemui/screenshot/' + name
            staged = read(STAGED, path)
            self.assertEqual(staged.count(addition), 1)
            self.assertEqual(staged.replace(addition, ''), read(BASE, path))

    def test_overlay_enables_drafts_only_for_guarded_system_receivers(self):
        defaults = ET.fromstring(read(STAGED, SYSUI + 'res/values/alpha_screenshot_action.xml'))
        self.assertEqual(
            [n.text for n in defaults.findall('bool') if n.attrib.get('name') == 'config_alpha_screenshot_action_enabled'],
            ['false'],
        )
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

        for directory, target in {
            'alpha-native/alpha-overlay/src/main': '.AlphaAssistSheetActivity',
            'alpha-native/alpha-apps/assistant/src/main': '.AssistantActivity',
            'app/manifests/launcher': '.AlphaScreenshotIntakeActivity',
        }.items():
            manifest = ET.parse(REPO / 'apps/app/android' / directory / 'AndroidManifest.xml')
            aliases = [
                node for node in manifest.findall('application/activity-alias')
                if node.get(ANDROID + 'name') == '${applicationId}.AlphaSavedScreenshot'
            ]
            self.assertEqual(len(aliases), 1, directory)
            alias = aliases[0]
            self.assertEqual(alias.get(ANDROID + 'targetActivity'), target)
            self.assertEqual(alias.get(ANDROID + 'exported'), 'true')
            self.assertEqual(alias.get(ANDROID + 'permission'), 'android.permission.STATUS_BAR_SERVICE')
            self.assertIsNone(alias.find('intent-filter'))
        for variant in ['core', 'launcher']:
            manifest = ET.parse(REPO / 'apps/app/android/app/manifests' / variant / 'AndroidManifest.xml')
            services = [
                node for node in manifest.findall('application/service')
                if node.get(ANDROID + 'name') == '.overlay.AlphaSavedScreenshotService'
            ]
            self.assertEqual(len(services), 1 if variant == 'core' else 0)
            for service in services:
                self.assertEqual(service.get(ANDROID + 'exported'), 'true')
                self.assertEqual(service.get(ANDROID + 'permission'), 'android.permission.STATUS_BAR_SERVICE')
                self.assertIsNone(service.find('intent-filter'))

    def test_systemui_and_wms_patches_preserve_preview_share_and_safety_invariants(self):
        provider = read(STAGED, SYSUI + 'src/com/android/systemui/screenshot/ScreenshotActionsProvider.kt')
        self.assertIn('actionsCallback.providePreviewAction(', provider)
        self.assertIn('actionIntentCreator.createEdit(result.uri)', provider)
        self.assertIn('R.string.screenshot_share_label', provider)
        self.assertIn('R.bool.config_alpha_screenshot_action_enabled', provider)
        self.assertIn('request.alphaDraft != null', provider)
        self.assertIn('request.customSaveUri == null', provider)
        self.assertIn('ActivityManager.getCurrentUser() == owner.identifier', provider)
        self.assertIn('!keyguard.isKeyguardLocked', provider)
        self.assertIn('!keyguard.isDeviceLocked(owner.identifier)', provider)
        self.assertIn('isUserUnlocked(owner) == true', provider)
        saved = provider[provider.index('override fun setCompletedScreenshot('):provider.index('override fun onAssistContent(')]
        self.assertIn('if (this.result != null)', saved)
        self.assertIn('result.user != request.userHandle', saved)
        self.assertIn('actionIntentCreator.createAddToChat(result, draft.sourcePackage, checkEditor)', saved)
        self.assertIn('if (!draft.stillCurrent() || !draftIsCurrent())', saved)
        self.assertIn('AlphaScreenshotActionPolicy.putEditorClaim(intent, claim, draft.at)', saved)
        self.assertIn('context.startServiceAsUser(intent, result.user)', saved)
        self.assertIn('Activity.RESULT_CANCELED -> offerDraft(result, draft, checkEditor = false)', saved)
        self.assertIn('if (answered) return', saved)
        self.assertIn('actionsCallback.isCurrentScreenshot()', saved)
        self.assertIn('!actionExecutor.viewProxy.isDismissing', saved)
        self.assertIn('unlockedOwner()', saved)
        self.assertIn('context.startActivityAsUser(intent, result.user)', saved)
        self.assertEqual(provider.count('createAddToChat('), 1)
        self.assertNotIn('provideAddToChatButton', provider)

        creator = read(STAGED, SYSUI + 'src/com/android/systemui/screenshot/ActionIntentCreator.kt')
        for required in [
            'AlphaScreenshotActionPolicy.ACTION_ADD_SCREENSHOT_TO_CHAT',
            'AlphaScreenshotActionPolicy.EXTRA_SOURCE_PACKAGE',
            'AlphaScreenshotActionPolicy.isAdmittedTarget(',
            'packageManager.resolveServiceAsUser(',
            'packageManager.resolveActivityAsUser(',
            'PackageManager.MATCH_SYSTEM_ONLY',
            'UserHandle.getUserId(app.uid)',
            'ContentProvider.getUserIdFromUri(result.uri, owner) != owner',
            'uriWithoutUserId(result.uri)',
            'uri.authority != "media"',
            'putExtra(Intent.EXTRA_STREAM, uri)',
            'ClipData.Item(uri)',
            'Intent.FLAG_GRANT_READ_URI_PERMISSION',
            'Intent.FLAG_ACTIVITY_NEW_TASK',
            'Intent.FLAG_ACTIVITY_SINGLE_TOP',
        ]:
            self.assertIn(required, creator)
        add_fn = creator[creator.index('fun createAddToChat('):creator.index('fun createLongScreenshotIntent(')]
        self.assertNotIn('FLAG_GRANT_WRITE_URI_PERMISSION', add_fn)
        self.assertNotIn('FLAG_ACTIVITY_CLEAR_TASK', add_fn)
        self.assertNotIn('FLAG_GRANT_PERSISTABLE_URI_PERMISSION', add_fn)
        self.assertNotIn('Intent.createChooser', add_fn)

        processor = read(STAGED, SYSUI + 'src/com/android/systemui/screenshot/policy/PolicyRequestProcessor.kt')
        self.assertIn('type.type is FullScreen', processor)
        self.assertIn('type.owner == defaultOwner', processor)
        self.assertIn('displayId != expectedDisplay || systemUiState.shadeExpanded', processor)
        self.assertIn('topActivity ?: return null', processor)
        self.assertIn('topActivityInfo?.applicationInfo ?: return null', processor)
        self.assertIn('isRealActivityAppLockEnabled', processor)
        self.assertIn('!AlphaScreenshotActionPolicy.isEligibleActivity(', processor)
        self.assertIn('root.draftActivity(expectedDisplay, owner) ?: return null', processor)
        self.assertIn('getTasks(limit, false, false, expectedDisplay)', processor)
        self.assertIn('for (child in root.childTasksTopDown())', processor)
        self.assertIn('!AlphaScreenshotActionPolicy.isEligibleTask(', processor)
        self.assertIn('leaves.remove(child.id) ?: return null', processor)
        self.assertIn('task.draftActivity(expectedDisplay, owner) ?: return null', processor)
        self.assertIn('!AlphaScreenshotActionPolicy.appLockStateKnown(', processor)
        self.assertIn('task.realActivity?.packageName,', processor)
        self.assertIn('android.security.Flags.appLockCore()', processor)
        self.assertIn('children.add(DraftLeaf(child, top))', processor)
        self.assertIn('it.task.id == type.contentTask.taskId &&', processor)
        self.assertIn('it.activity.visible &&', processor)
        self.assertIn('it.activity.component == window.activity.component', processor)
        self.assertIn('!AlphaScreenshotActionPolicy.isChatOnlyScreenshot(source)', processor)
        self.assertIn('ScreenshotData.AlphaDraft(requestedAt, source)', processor)
        self.assertIn('leaves.values.any { it.isVisible || it.isVisibleRequested }', processor)
        self.assertLess(processor.index('val screenshot = modify(original, type)'),
                        processor.index('val after = displayTasks.getDisplayContent(sourceDisplay)'))
        self.assertIn('before == after.draftWindows(sourceDisplay)', processor)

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

        check(AlphaScreenshotActionPolicy.TARGETS.equals(java.util.List.of(overlay, assistant, core)),
                "admitted target priority");
        String permission = "android.permission.STATUS_BAR_SERVICE";
        String alias = ".AlphaSavedScreenshot";
        for (String pkg : java.util.List.of(overlay, assistant, core)) {
            check(AlphaScreenshotActionPolicy.isAdmittedTarget(
                    10, 10, pkg, pkg + alias, true, true, permission, true, true, false),
                    "guarded intake for same user " + pkg);
            check(AlphaScreenshotActionPolicy.isAdmittedTarget(
                    10, 10, pkg, pkg + ".overlay.AlphaSavedScreenshotService",
                    true, true, permission, true, true, false) == core.equals(pkg),
                    "only Core may receive an editor claim " + pkg);
        }

        for (String pkg : java.util.List.of(core, overlay, "com.android.chrome")) {
            check(AlphaScreenshotActionPolicy.isEligibleTask(pkg, 10, 10), "eligible task " + pkg);
            check(!AlphaScreenshotActionPolicy.isEligibleTask(pkg, 10, 0), "mixed profile " + pkg);
            check(!AlphaScreenshotActionPolicy.isEligibleTask(pkg, -1, -1), "unknown owner " + pkg);
            check(AlphaScreenshotActionPolicy.appLockStateKnown(pkg, pkg, true), "nested activity");
            check(!AlphaScreenshotActionPolicy.appLockStateKnown(null, pkg, true), "unknown lock owner");
            check(!AlphaScreenshotActionPolicy.appLockStateKnown("com.example.other", pkg, true),
                    "real activity cannot attest a different package");
            check(AlphaScreenshotActionPolicy.appLockStateKnown("com.example.other", pkg, false),
                    "cross-package activity when App Lock is off");
            for (int mask = 0; mask < 16; mask++) {
                boolean unlocked = (mask & 1) != 0;
                int taskUser = (mask & 2) != 0 ? 10 : 0;
                int appUser = (mask & 4) != 0 ? 10 : 0;
                String app = (mask & 8) != 0 ? pkg : "com.example.other";
                check(AlphaScreenshotActionPolicy.isEligibleActivity(pkg, taskUser, 10, app, appUser, !unlocked)
                        == (mask == 15), "live task activity " + pkg + " mask " + mask);
            }
        }
        for (String pkg : new String[]{null, "", " ", assistant, "com.android.systemui",
                "com.android.credentialmanager", "com.android.permissioncontroller",
                "com.google.android.setupwizard", "com.x8bit.bitwarden",
                "com.google.android.apps.authenticator2", "com.android.vpndialogs",
                "com.android.certinstaller", "com.android.keychain", "com.azure.authenticator",
                "com.yubico.yubioath", "com.beemdevelopment.aegis", "com.lastpass.lpandroid",
                "com.dashlane", "org.keepassxc.android", "com.kunzisoft.keepass.free",
                "com.kunzisoft.keepass.libre", "com.nordpass.android.app.password.manager",
                "com.google.android.apps.walletnfcrel", "ai.alphacompute.wallet",
                "ai.alphacompute.native.wallet"}) {
            check(!AlphaScreenshotActionPolicy.isEligibleTask(pkg, 0, 0), "protected task " + pkg);
            check(!AlphaScreenshotActionPolicy.isEligibleActivity(pkg, 0, 0, pkg, 0, false),
                    "protected activity in a child task " + pkg);
        }
        for (int mask = 0; mask < 512; mask++) {
            boolean sameUser = (mask & 1) != 0;
            boolean actEnabled = (mask & 2) != 0;
            boolean exported = (mask & 4) != 0;
            boolean appEnabled = (mask & 8) != 0;
            boolean systemApp = (mask & 16) != 0;
            boolean suspended = (mask & 32) != 0;
            boolean validPkg = (mask & 64) != 0;
            boolean guarded = (mask & 128) != 0;
            boolean exactClass = (mask & 256) != 0;
            String pkg = validPkg ? overlay : "com.evil.fake";
            boolean actual = AlphaScreenshotActionPolicy.isAdmittedTarget(
                    0, sameUser ? 0 : 10, pkg,
                    pkg + (exactClass ? alias : ".AddScreenshotToChatAlias"),
                    actEnabled, exported, guarded ? permission : null, appEnabled, systemApp, suspended);
            check(actual == (mask == (511 ^ 32)), "matrix mask " + mask);
        }
        check(!AlphaScreenshotActionPolicy.isAdmittedTarget(
                -1, -1, overlay, overlay + alias, true, true, permission, true, true, false),
                "negative user rejected");
        check(!AlphaScreenshotActionPolicy.isAdmittedTarget(
                0, 0, overlay, "", true, true, permission, true, true, false), "blank class rejected");
        for (String denied : java.util.List.of("", "ai.alphacompute.permission.AGENT_IPC")) {
            check(!AlphaScreenshotActionPolicy.isAdmittedTarget(
                    0, 0, core, core + alias, true, true, denied, true, true, false),
                    "untrusted permission rejected");
        }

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
