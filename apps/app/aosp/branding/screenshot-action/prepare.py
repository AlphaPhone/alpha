#!/usr/bin/env python3
"""Deterministic, task-local preparation for Alpha OS screenshot-to-chat actions."""
from pathlib import Path
import argparse
import difflib
import hashlib
import json
import sys

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT.parent / 'system-entry'))
from portable_tools import reject_symlinks, require, safe_relative_path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--inputs-root', type=Path, default=ROOT / '.cache')
parser.add_argument(
    '--write-manifest',
    action='store_true',
    help='Write regenerated patch and manifest.json instead of checking against existing manifest',
)
args = parser.parse_args()
DATA = args.inputs_root.resolve()
BASE = DATA / 'baseline'
OUT = DATA / 'staged'
INPUTS = json.loads((ROOT / 'SOURCE-INPUTS.json').read_text())
SYSUI = 'packages/SystemUI/'
WINDOW = 'core/java/android/window/'
WM = 'services/core/java/com/android/server/wm/'
changes = {}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def original(path):
    relative = safe_relative_path(path, 'baseline path')
    target = BASE / relative
    reject_symlinks(target, DATA, 'baseline path')
    data = target.read_bytes()
    row = next(x for x in INPUTS['files'] if x['path'] == path)
    require(sha(data) == row['beforeSha256'], 'Pinned source drift: ' + path)
    return data.decode()


def replace_once(text, old, new):
    require(text.count(old) == 1, 'Source anchor drift: ' + old)
    return text.replace(old, new, 1)


def edit(path, text):
    changes[path] = (original(path), text)


def add(path, text):
    relative = safe_relative_path(path, 'new file path')
    require(not (BASE / relative).exists(), 'Added path already exists in baseline: ' + path)
    changes[path] = (None, text)


add(
    WM + 'AlphaScreenshotExclusionPolicy.java',
    '''/* Copyright (C) 2026 The Android Open Source Project
 * Licensed under the Apache License, Version 2.0. */
package com.android.server.wm;

/** Pure policy identifying Alpha chat overlay windows excluded from display screenshots. */
public final class AlphaScreenshotExclusionPolicy {
    public static final String PACKAGE_OVERLAY = "ai.alphacompute.os.overlay";
    public static final String PACKAGE_CORE = "ai.alphacompute.alphaphone";

    public static final int FIRST_APPLICATION_WINDOW = 1;
    public static final int LAST_APPLICATION_WINDOW = 99;
    public static final int FIRST_SUB_WINDOW = 1000;
    public static final int LAST_SUB_WINDOW = 1999;
    public static final int TYPE_WALLPAPER = 2013;
    public static final int TYPE_VOICE_INTERACTION = 2031;
    public static final int TYPE_ACCESSIBILITY_OVERLAY = 2032;
    public static final int TYPE_VOICE_INTERACTION_STARTING = 2033;
    public static final int TYPE_APPLICATION_OVERLAY = 2038;

    private AlphaScreenshotExclusionPolicy() {}

    public static boolean isChatOverlayWindowType(int windowType) {
        return windowType == TYPE_VOICE_INTERACTION
                || windowType == TYPE_VOICE_INTERACTION_STARTING
                || windowType == TYPE_APPLICATION_OVERLAY
                || windowType == TYPE_ACCESSIBILITY_OVERLAY;
    }

    public static boolean shouldExcludeWindow(
            String owningPackage, int windowType, boolean visible) {
        if (!visible || owningPackage == null) {
            return false;
        }
        if (PACKAGE_OVERLAY.equals(owningPackage)) {
            return true;
        }
        return PACKAGE_CORE.equals(owningPackage) && isChatOverlayWindowType(windowType);
    }

    public static boolean isUnderlyingAppWindow(int windowType) {
        return (windowType >= FIRST_APPLICATION_WINDOW && windowType <= LAST_APPLICATION_WINDOW)
                || (windowType >= FIRST_SUB_WINDOW && windowType <= LAST_SUB_WINDOW)
                || windowType == TYPE_WALLPAPER;
    }
}
''',
)

sci_path = WINDOW + 'ScreenCaptureInternal.java'
sci_text = original(sci_path)
sci_text = replace_once(
    sci_text,
    '''            /**
             * An array of {@link SurfaceControl} layer handles to exclude.
             */
            public T setExcludeLayers(@Nullable SurfaceControl[] excludeLayers) {
                mExcludeLayers = excludeLayers;
                return getThis();
            }''',
    '''            /**
             * An array of {@link SurfaceControl} layer handles to exclude.
             */
            public T setExcludeLayers(@Nullable SurfaceControl[] excludeLayers) {
                mExcludeLayers = excludeLayers;
                return getThis();
            }

            /**
             * Appends additional {@link SurfaceControl} layer handles to exclude without
             * discarding any caller-supplied excluded layers.
             */
            public T addExcludeLayers(@Nullable SurfaceControl[] extraExcludeLayers) {
                if (extraExcludeLayers == null || extraExcludeLayers.length == 0) {
                    return getThis();
                }
                if (mExcludeLayers == null || mExcludeLayers.length == 0) {
                    mExcludeLayers = extraExcludeLayers;
                    return getThis();
                }
                SurfaceControl[] merged =
                        new SurfaceControl[mExcludeLayers.length + extraExcludeLayers.length];
                System.arraycopy(mExcludeLayers, 0, merged, 0, mExcludeLayers.length);
                System.arraycopy(
                        extraExcludeLayers, 0, merged, mExcludeLayers.length,
                        extraExcludeLayers.length);
                mExcludeLayers = merged;
                return getThis();
            }''',
)
edit(sci_path, sci_text)

wms_path = WM + 'WindowManagerService.java'
wms_text = original(wms_path)
wms_text = replace_once(
    wms_text,
    '''        ScreenCaptureInternal.LayerCaptureArgs layerCaptureArgs =
                getCaptureArgs(displayId, captureArgs);
        ScreenCaptureInternal.captureLayers(layerCaptureArgs, listener);

        if (Binder.getCallingUid() != SYSTEM_UID) {
            // Release the SurfaceControl objects only if the caller is not in system server as no
            // parcelling occurs in this case.
            layerCaptureArgs.release();
        }''',
    '''        final boolean releaseCaptured = Binder.getCallingUid() != SYSTEM_UID;
        final ArrayList<SurfaceControl> alphaExcluded = new ArrayList<>();
        ScreenCaptureInternal.LayerCaptureArgs layerCaptureArgs = null;
        try {
            layerCaptureArgs = getCaptureArgs(displayId, captureArgs, alphaExcluded);
            ScreenCaptureInternal.captureLayers(layerCaptureArgs, listener);
        } finally {
            if (releaseCaptured && layerCaptureArgs != null) {
                // Release the SurfaceControl objects only if the caller is not in system server as no
                // parcelling occurs in this case.
                layerCaptureArgs.release();
            } else {
                for (int i = 0; i < alphaExcluded.size(); i++) {
                    alphaExcluded.get(i).release();
                }
                if (releaseCaptured && captureArgs != null) {
                    captureArgs.release();
                }
            }
        }''',
)
wms_text = replace_once(
    wms_text,
    '''    @VisibleForTesting
    ScreenCaptureInternal.LayerCaptureArgs getCaptureArgs(
            int displayId, @Nullable ScreenCaptureInternal.CaptureArgs captureArgs) {
        final SurfaceControl displaySurfaceControl;
        synchronized (mGlobalLock) {
            DisplayContent displayContent = mRoot.getDisplayContent(displayId);
            if (displayContent == null) {
                throw new IllegalArgumentException("Trying to screenshot and invalid display: "
                        + displayId);
            }

            displaySurfaceControl = displayContent.getSurfaceControl();

            if (captureArgs == null) {
                captureArgs = new ScreenCaptureInternal.CaptureArgs.Builder<>().build();
            }

            if (captureArgs.mSourceCrop.isEmpty()) {
                displayContent.getBounds(mTmpRect);
                mTmpRect.offsetTo(0, 0);
            } else {
                mTmpRect.set(captureArgs.mSourceCrop);
            }
        }

        return new ScreenCaptureInternal.LayerCaptureArgs.Builder(
                        displaySurfaceControl, captureArgs)
                .setSourceCrop(mTmpRect)
                .build();
    }''',
    '''    @VisibleForTesting
    ScreenCaptureInternal.LayerCaptureArgs getCaptureArgs(
            int displayId, @Nullable ScreenCaptureInternal.CaptureArgs captureArgs) {
        return getCaptureArgs(displayId, captureArgs, null);
    }

    private ScreenCaptureInternal.LayerCaptureArgs getCaptureArgs(
            int displayId,
            @Nullable ScreenCaptureInternal.CaptureArgs captureArgs,
            @Nullable ArrayList<SurfaceControl> alphaExcluded) {
        final SurfaceControl displaySurfaceControl;
        synchronized (mGlobalLock) {
            DisplayContent displayContent = mRoot.getDisplayContent(displayId);
            if (displayContent == null) {
                throw new IllegalArgumentException("Trying to screenshot and invalid display: "
                        + displayId);
            }

            displaySurfaceControl = displayContent.getSurfaceControl();

            if (captureArgs == null) {
                captureArgs = new ScreenCaptureInternal.CaptureArgs.Builder<>().build();
            }

            if (captureArgs.mSourceCrop.isEmpty()) {
                displayContent.getBounds(mTmpRect);
                mTmpRect.offsetTo(0, 0);
            } else {
                mTmpRect.set(captureArgs.mSourceCrop);
            }

            if (alphaExcluded != null && captureArgs.mUid == -1) {
                collectAlphaExcludedScreenshotLayers(displayContent, alphaExcluded);
            }
        }

        ScreenCaptureInternal.LayerCaptureArgs.Builder builder =
                new ScreenCaptureInternal.LayerCaptureArgs.Builder(
                                displaySurfaceControl, captureArgs)
                        .setSourceCrop(mTmpRect);
        if (alphaExcluded != null && !alphaExcluded.isEmpty()) {
            builder.addExcludeLayers(alphaExcluded.toArray(new SurfaceControl[0]));
        }
        return builder.build();
    }

    private static void collectAlphaExcludedScreenshotLayers(
            DisplayContent displayContent, ArrayList<SurfaceControl> outExcluded) {
        final boolean[] hasUnderlyingVisible = new boolean[1];
        displayContent.forAllWindows(window -> {
            if (!window.isVisible() || window.mSurfaceControl == null) {
                return;
            }
            if (AlphaScreenshotExclusionPolicy.shouldExcludeWindow(
                    window.getOwningPackage(), window.mAttrs.type, true)) {
                if (window.mSurfaceControl.isValid()) {
                    outExcluded.add(new SurfaceControl(
                            window.mSurfaceControl,
                            "WindowManagerService.alphaScreenshotExclude"));
                }
            } else if (AlphaScreenshotExclusionPolicy.isUnderlyingAppWindow(
                    window.mAttrs.type)) {
                hasUnderlyingVisible[0] = true;
            }
        }, true);
        if (!hasUnderlyingVisible[0]) {
            for (int i = 0; i < outExcluded.size(); i++) {
                outExcluded.get(i).release();
            }
            outExcluded.clear();
        }
    }''',
)
edit(wms_path, wms_text)

screenshot_pkg = SYSUI + 'src/com/android/systemui/screenshot/'
add(
    screenshot_pkg + 'AlphaScreenshotActionPolicy.java',
    '''/* Copyright (C) 2026 The Android Open Source Project
 * Licensed under the Apache License, Version 2.0. */
package com.android.systemui.screenshot;

import android.content.Intent;
import android.os.Parcel;
import android.os.ResultReceiver;
import java.util.List;
import java.util.Set;

public final class AlphaScreenshotActionPolicy {
    public static final String ACTION_ADD_SCREENSHOT_TO_CHAT =
            "ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT";
    public static final String EXTRA_SOURCE_PACKAGE =
            "ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE";
    public static final String EXTRA_SCREENSHOT_AT = "ai.alphacompute.extra.SCREENSHOT_AT";
    public static final String EXTRA_SCREENSHOT_CLAIM = "ai.alphacompute.extra.SCREENSHOT_CLAIM";
    public static final String MIME_PNG = "image/png";
    public static final String PACKAGE_OVERLAY = "ai.alphacompute.os.overlay";
    public static final String PACKAGE_ASSISTANT = "ai.alphacompute.native.assistant";
    public static final String PACKAGE_CORE = "ai.alphacompute.alphaphone";
    public static final String EDITOR_SERVICE = PACKAGE_CORE + ".overlay.AlphaSavedScreenshotService";
    public static final List<String> TARGETS =
            List.of(PACKAGE_OVERLAY, PACKAGE_ASSISTANT, PACKAGE_CORE);
    public static final String ALIAS = ".AlphaSavedScreenshot";
    public static final String STATUS_BAR_SERVICE_PERMISSION =
            "android.permission.STATUS_BAR_SERVICE";
    private static final Set<String> PROTECTED_TASKS = Set.of(
            "com.android.systemui",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.credentialmanager",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.vpndialogs",
            "com.android.certinstaller",
            "com.android.keychain",
            "com.android.emergency",
            "com.google.android.apps.safetyhub",
            "com.google.android.setupwizard",
            "com.android.setupwizard",
            "com.android.provision",
            "com.google.android.apps.restore",
            "com.android.managedprovisioning",
            "com.google.android.onetimeinitializer",
            "com.google.android.apps.walletnfcrel",
            "ai.alphacompute.wallet",
            "ai.alphacompute.native.wallet",
            "proton.android.pass",
            "com.x8bit.bitwarden",
            "com.onepassword.android",
            "com.agilebits.onepassword",
            "keepass2android.keepass2android",
            "org.keepassxc.android",
            "com.kunzisoft.keepass.free",
            "com.kunzisoft.keepass.libre",
            "com.lastpass.lpandroid",
            "com.dashlane",
            "com.nordpass.android.app.password.manager",
            "com.google.android.apps.authenticator2",
            "com.authy.authy",
            "com.azure.authenticator",
            "com.yubico.yubioath",
            "com.beemdevelopment.aegis");

    private AlphaScreenshotActionPolicy() {}

    /** Hand Core a framework receiver carrying the callback's binder. */
    public static void putEditorClaim(Intent intent, ResultReceiver claim, long capturedAt) {
        Parcel parcel = Parcel.obtain();
        try {
            claim.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            intent.putExtra(EXTRA_SCREENSHOT_CLAIM, ResultReceiver.CREATOR.createFromParcel(parcel));
            intent.putExtra(EXTRA_SCREENSHOT_AT, capturedAt);
        } finally {
            parcel.recycle();
        }
    }

    public static boolean isChatOverlayTask(String packageName) {
        return PACKAGE_OVERLAY.equals(packageName);
    }

    public static boolean isChatOnlyScreenshot(String packageName) {
        return PACKAGE_OVERLAY.equals(packageName) || PACKAGE_ASSISTANT.equals(packageName);
    }

    public static boolean isEligibleTask(String packageName, int taskUser, int owner) {
        return owner >= 0
                && taskUser == owner
                && packageName != null
                && !packageName.isBlank()
                && !PACKAGE_ASSISTANT.equals(packageName)
                && !PROTECTED_TASKS.contains(packageName);
    }

    public static boolean isEligibleActivity(
            String topPackage, int taskUser, int owner, String appPackage, int appUser, boolean locked) {
        return !locked && appUser == owner && isEligibleTask(topPackage, taskUser, owner)
                && topPackage.equals(appPackage);
    }

    public static boolean appLockStateKnown(
            String realPackage, String visiblePackage, boolean appLockEnabled) {
        return !appLockEnabled || (realPackage != null && realPackage.equals(visiblePackage));
    }

    public static boolean isAdmittedTarget(
            int userId,
            int targetUserId,
            String targetPackage,
            String targetClass,
            boolean activityEnabled,
            boolean exported,
            String activityPermission,
            boolean appEnabled,
            boolean systemApp,
            boolean suspended) {
        return userId >= 0
                && userId == targetUserId
                && targetPackage != null
                && TARGETS.contains(targetPackage)
                && ((targetPackage + ALIAS).equals(targetClass)
                        || (PACKAGE_CORE.equals(targetPackage) && EDITOR_SERVICE.equals(targetClass)))
                && activityEnabled
                && exported
                && STATUS_BAR_SERVICE_PERMISSION.equals(activityPermission)
                && appEnabled
                && systemApp
                && !suspended;
    }
}
''',
)

add(
    SYSUI + 'tests/src/com/android/systemui/screenshot/AlphaScreenshotClaimTest.java',
    '''/* Copyright (C) 2026 The Android Open Source Project
 * Licensed under the Apache License, Version 2.0. */
package com.android.systemui.screenshot;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Parcel;
import android.os.ResultReceiver;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class AlphaScreenshotClaimTest {
    @Test
    public void editorCanAcceptOrDeclineWithoutLoadingSystemUiClasses() throws Exception {
        for (int result : new int[] {Activity.RESULT_OK, Activity.RESULT_CANCELED}) {
            ArrayBlockingQueue<Integer> replies = new ArrayBlockingQueue<>(1);
            ResultReceiver callback = new ResultReceiver(null) {
                @Override
                protected void onReceiveResult(int code, Bundle data) {
                    replies.add(code);
                }
            };
            Intent draft = new Intent(AlphaScreenshotActionPolicy.ACTION_ADD_SCREENSHOT_TO_CHAT);
            AlphaScreenshotActionPolicy.putEditorClaim(draft, callback, 123L);
            Parcel wire = Parcel.obtain();
            try {
                draft.writeToParcel(wire, 0);
                wire.setDataPosition(0);
                Intent received = Intent.CREATOR.createFromParcel(wire);
                received.setExtrasClassLoader(ResultReceiver.class.getClassLoader());
                ResultReceiver claim = received.getParcelableExtra(
                        AlphaScreenshotActionPolicy.EXTRA_SCREENSHOT_CLAIM, ResultReceiver.class);
                assertNotNull(claim);
                assertEquals(123L, received.getLongExtra(
                        AlphaScreenshotActionPolicy.EXTRA_SCREENSHOT_AT, -1L));
                claim.send(result, null);
                assertEquals(Integer.valueOf(result), replies.poll(2, TimeUnit.SECONDS));
            } finally {
                wire.recycle();
            }
        }
    }
}
''',
)

policy_path = screenshot_pkg + 'policy/ScreenshotPolicy.kt'
policy_text = original(policy_path)
policy_text = replace_once(
    policy_text,
    'import com.android.systemui.screenshot.data.model.DisplayContentModel\n',
    'import com.android.systemui.screenshot.AlphaScreenshotActionPolicy\n'
    'import com.android.systemui.screenshot.data.model.DisplayContentModel\n',
)
policy_text = replace_once(
    policy_text,
    '''        // find the first (top) RootTask which is visible and not Picture-in-Picture
        val topRootTask =
            content.rootTasks.firstOrNull {
                it.isVisible && it.windowingMode != WindowConfiguration.WINDOWING_MODE_PINNED
            } ?: return defaultFullScreen''',
    '''        // find the first (top) RootTask which is visible and not Picture-in-Picture,
        // preferring the underlying app task beneath Alpha's translucent chat overlay.
        val topRootTask =
            content.rootTasks.firstOrNull {
                it.isVisible &&
                    it.windowingMode != WindowConfiguration.WINDOWING_MODE_PINNED &&
                    !AlphaScreenshotActionPolicy.isChatOverlayTask(it.topActivity?.packageName)
            }
                ?: content.rootTasks.firstOrNull {
                    it.isVisible && it.windowingMode != WindowConfiguration.WINDOWING_MODE_PINNED
                }
                ?: return defaultFullScreen''',
)
policy_text = replace_once(
    policy_text,
    '''        // Don't target a PIP window as the screenshot "content", it should only be used
        // to determine ownership (above).
        val contentTask =
            content.rootTasks
                .filter {
                    it.isVisible && it.windowingMode != WindowConfiguration.WINDOWING_MODE_PINNED
                }
                .flatMap { it.childTasksTopDown() }
                .first()''',
    '''        // Don't target a PIP window or Alpha's translucent chat overlay as the screenshot
        // "content" when an underlying app task is visible.
        val nonPipVisibleTasks =
            content.rootTasks
                .filter {
                    it.isVisible && it.windowingMode != WindowConfiguration.WINDOWING_MODE_PINNED
                }
                .flatMap { it.childTasksTopDown() }
        val contentTask =
            nonPipVisibleTasks.firstOrNull {
                !AlphaScreenshotActionPolicy.isChatOverlayTask(it.componentName?.packageName)
            } ?: nonPipVisibleTasks.first()''',
)
edit(policy_path, policy_text)

data_path = screenshot_pkg + 'ScreenshotData.kt'
edit(
    data_path,
    replace_once(
        original(data_path),
        '    val packageNameString\n',
        '''    class AlphaDraft(val at: Long, val sourcePackage: String, val stillCurrent: suspend () -> Boolean)
    var alphaDraft: AlphaDraft? = null

    val packageNameString
''',
    ),
)

processor_path = screenshot_pkg + 'policy/PolicyRequestProcessor.kt'
processor_text = replace_once(
    original(processor_path),
    'import android.app.ActivityTaskManager.RootTaskInfo\n',
    'import android.app.ActivityTaskManager\n'
    'import android.app.ActivityTaskManager.RootTaskInfo\n'
    'import android.app.TaskInfo\n',
)
processor_text = replace_once(
    processor_text,
    'import com.android.systemui.screenshot.ImageCapture\n',
    'import com.android.systemui.screenshot.AlphaScreenshotActionPolicy\n'
    'import com.android.systemui.screenshot.ImageCapture\n',
)
processor_text = replace_once(
    processor_text,
    'import com.android.systemui.screenshot.data.repository.DisplayContentRepository\n',
    'import com.android.systemui.screenshot.data.model.ChildTaskModel\n'
    'import com.android.systemui.screenshot.data.model.DisplayContentModel\n'
    'import com.android.systemui.screenshot.data.repository.DisplayContentRepository\n',
)
processor_text = replace_once(
    processor_text,
    'import kotlinx.coroutines.CoroutineDispatcher\n',
    'import kotlinx.coroutines.CancellationException\nimport kotlinx.coroutines.CoroutineDispatcher\n',
)
processor_text = replace_once(
    processor_text,
    'import android.os.UserHandle\n',
    'import android.os.SystemClock\nimport android.os.UserHandle\n',
)
processor_text = replace_once(
    processor_text,
    '        val displayContent = displayTasks.getDisplayContent(original.displayId)',
    '        val requestedAt = SystemClock.elapsedRealtime()\n'
    '        val displayContent = displayTasks.getDisplayContent(original.displayId)',
)
processor_text = replace_once(
    processor_text,
    'private const val TAG = "PolicyRequestProcessor"',
    'private const val TAG = "PolicyRequestProcessor"\n'
    'private const val ALPHA_DRAFT_MAX_AGE_MS = 8_000L',
)
processor_text = replace_once(
    processor_text,
    '        return modify(original, type)',
    '''        val sourceDisplay = original.displayId
        val before =
            if (
                type.type is FullScreen &&
                    type.owner == defaultOwner &&
                    type.contentTask.taskId >= 0 &&
                    !AlphaScreenshotActionPolicy.isChatOnlyScreenshot(type.contentTask.component?.packageName)
            ) {
                displayContent.draftWindows(sourceDisplay)
            } else null
        val screenshot = modify(original, type)
        val source = before?.firstNotNullOfOrNull { window ->
            window.children.firstOrNull {
                it.task.id == type.contentTask.taskId &&
                    it.activity.visible &&
                    it.activity.component == window.activity.component
            }?.activity?.component?.packageName
        }
        if (before != null && source != null && !AlphaScreenshotActionPolicy.isChatOnlyScreenshot(source)) {
            val draft = ScreenshotData.AlphaDraft(requestedAt, source) {
                try {
                    val after = displayTasks.getDisplayContent(sourceDisplay)
                    before == after.draftWindows(sourceDisplay) &&
                        SystemClock.elapsedRealtime() - requestedAt in 0L until ALPHA_DRAFT_MAX_AGE_MS
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
            if (draft.stillCurrent()) screenshot.alphaDraft = draft
        }
        return screenshot
    }

    private data class DraftActivity(
        val component: ComponentName,
        val uid: Int,
        val visible: Boolean,
        val focused: Boolean,
        val frame: Rect?,
    )

    private data class DraftLeaf(val task: ChildTaskModel, val activity: DraftActivity)

    private data class DraftWindow(
        val taskId: Int,
        val activity: DraftActivity,
        val windowingMode: Int,
        val bounds: Rect,
        val children: List<DraftLeaf>,
    )

    private fun TaskInfo.draftActivity(expectedDisplay: Int, owner: Int): DraftActivity? {
        val top = topActivity ?: return null
        val app = topActivityInfo?.applicationInfo ?: return null
        if (
            displayId != expectedDisplay ||
                app.uid < 0 ||
                isVisible != isVisibleRequested ||
                !AlphaScreenshotActionPolicy.isEligibleActivity(
                    top.packageName,
                    userId,
                    owner,
                    app.packageName,
                    UserHandle.getUserId(app.uid),
                    isRealActivityAppLockEnabled,
                )
        ) return null
        return DraftActivity(
            top, app.uid, isVisible, isFocused, topActivityMainWindowFrame?.let { Rect(it) }
        )
    }

    private suspend fun DisplayContentModel.draftWindows(expectedDisplay: Int): List<DraftWindow>? {
        if (displayId != expectedDisplay || systemUiState.shadeExpanded) return null
        val roots = rootTasks.filter { it.isVisible }
        if (roots.isEmpty()) return null
        val running = try {
            withContext(background) {
                val limit = roots.sumOf { it.childTaskIds.size } + 1
                ActivityTaskManager.getInstance().getTasks(limit, false, false, expectedDisplay)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val leaves = mutableMapOf<Int, TaskInfo>()
        for (task in running) {
            if (leaves.put(task.taskId, task) != null) return null
        }
        val owner = defaultOwner.identifier
        val windows = mutableListOf<DraftWindow>()
        for (root in roots) {
            val activity = root.draftActivity(expectedDisplay, owner) ?: return null
            val children = mutableListOf<DraftLeaf>()
            for (child in root.childTasksTopDown()) {
                if (
                    !AlphaScreenshotActionPolicy.isEligibleTask(
                        child.componentName?.packageName,
                        child.userId,
                        owner,
                    )
                ) return null
                val task = leaves.remove(child.id) ?: return null
                val top = task.draftActivity(expectedDisplay, owner) ?: return null
                if (
                    !AlphaScreenshotActionPolicy.appLockStateKnown(
                        task.realActivity?.packageName,
                        top.component.packageName,
                        android.security.Flags.appLockCore(),
                    )
                ) return null
                children.add(DraftLeaf(child, top))
            }
            if (children.none { it.activity.visible && it.activity.component == activity.component }) {
                return null
            }
            windows.add(
                DraftWindow(root.taskId, activity, root.windowingMode, Rect(root.bounds), children)
            )
        }
        return windows.takeUnless { leaves.values.any { it.isVisible || it.isVisibleRequested } }''',
)
edit(processor_path, processor_text)

creator_path = screenshot_pkg + 'ActionIntentCreator.kt'
creator_text = replace_once(
    original(creator_path),
    'import android.content.pm.PackageManager\n',
    'import android.content.pm.ApplicationInfo\nimport android.content.pm.ComponentInfo\n'
    'import android.content.pm.PackageManager\n',
)
creator_text = replace_once(
    creator_text,
    '    /** @return an Intent to start the LongScreenshotActivity */',
    '''    suspend fun createAddToChat(
        result: ScreenshotSavedResult,
        sourcePackage: String,
        checkEditor: Boolean,
    ): Intent? = withContext(backgroundDispatcher) {
        val owner = result.user.identifier
        val uri = uriWithoutUserId(result.uri)
        if (
            ContentProvider.getUserIdFromUri(result.uri, owner) != owner ||
                uri.scheme != "content" ||
                uri.authority != "media"
        ) {
            return@withContext null
        }
        val intent = Intent(AlphaScreenshotActionPolicy.ACTION_ADD_SCREENSHOT_TO_CHAT)
            .setDataAndType(uri, AlphaScreenshotActionPolicy.MIME_PNG)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, result.subject)
            .putExtra(AlphaScreenshotActionPolicy.EXTRA_SOURCE_PACKAGE, sourcePackage)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData(
            ClipDescription("screenshot", arrayOf(AlphaScreenshotActionPolicy.MIME_PNG)),
            ClipData.Item(uri),
        )
        fun admitted(info: ComponentInfo, permission: String?): Boolean {
            val app = info.applicationInfo ?: return false
            return intent.component == ComponentName(info.packageName, info.name) &&
                app.packageName == info.packageName &&
                AlphaScreenshotActionPolicy.isAdmittedTarget(
                    owner,
                    UserHandle.getUserId(app.uid),
                    info.packageName,
                    info.name,
                    info.enabled,
                    info.exported,
                    permission,
                    app.enabled,
                    app.flags and
                        (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                    app.flags and ApplicationInfo.FLAG_SUSPENDED != 0,
                )
        }
        if (checkEditor) {
            intent.component = ComponentName(
                AlphaScreenshotActionPolicy.PACKAGE_CORE,
                AlphaScreenshotActionPolicy.EDITOR_SERVICE,
            )
            val service = packageManager.resolveServiceAsUser(
                intent,
                PackageManager.MATCH_SYSTEM_ONLY,
                owner,
            )?.serviceInfo
            if (service != null && admitted(service, service.permission)) return@withContext intent
        }
        for (pkg in AlphaScreenshotActionPolicy.TARGETS) {
            intent.component = ComponentName(pkg, pkg + AlphaScreenshotActionPolicy.ALIAS)
            val info = packageManager.resolveActivityAsUser(
                intent,
                PackageManager.MATCH_SYSTEM_ONLY,
                owner,
            )?.activityInfo ?: continue
            if (admitted(info, info.permission)) {
                return@withContext intent
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        }
        null
    }

    /** @return an Intent to start the LongScreenshotActivity */''',
)
edit(creator_path, creator_text)

controller_path = screenshot_pkg + 'ScreenshotActionsController.kt'
edit(
    controller_path,
    replace_once(
        original(controller_path),
        '        fun providePreviewAction(previewAction: PreviewAction) {',
        '''        fun isCurrentScreenshot(): Boolean = screenshotId == currentScreenshotId

        fun providePreviewAction(previewAction: PreviewAction) {''',
    ),
)

provider_path = screenshot_pkg + 'ScreenshotActionsProvider.kt'
provider_text = replace_once(
    original(provider_path),
    'import android.app.assist.AssistContent\n',
    '''import android.app.Activity
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.ServiceStartNotAllowedException
import android.app.assist.AssistContent
import android.content.ActivityNotFoundException
''',
)
provider_text = replace_once(
    provider_text,
    'import android.provider.DocumentsContract\nimport android.util.Log\n',
    '''import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.UserManager
import android.provider.DocumentsContract
import android.util.Log
import android.view.Display
import android.view.WindowManager.ScreenshotSource
''',
)
provider_text = replace_once(
    provider_text,
    '    private var webUri: Uri? = null',
    '''    private var webUri: Uri? = null
    private var allowDraft =
        request.alphaDraft != null &&
            request.customSaveUri == null &&
            request.displayId == Display.DEFAULT_DISPLAY &&
            context.resources.getBoolean(R.bool.config_alpha_screenshot_action_enabled) &&
            when (request.source) {
                ScreenshotSource.SCREENSHOT_KEY_CHORD,
                ScreenshotSource.SCREENSHOT_KEY_OTHER,
                ScreenshotSource.SCREENSHOT_GLOBAL_ACTIONS,
                ScreenshotSource.SCREENSHOT_VENDOR_GESTURE,
                ScreenshotSource.SCREENSHOT_SCREEN_CAPTURE_UI -> true
                else -> false
            } &&
            unlockedOwner()

    private fun unlockedOwner(): Boolean {
        val owner = request.userHandle
        return try {
            val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return false
            ActivityManager.getCurrentUser() == owner.identifier &&
                !keyguard.isKeyguardLocked &&
                !keyguard.isDeviceLocked(owner.identifier) &&
                context.getSystemService(UserManager::class.java)?.isUserUnlocked(owner) == true
        } catch (_: SecurityException) {
            false
        }
    }''',
)
provider_text = replace_once(
    provider_text,
    '                if (Flags.deleteAfterScrollCapture()) {',
    '                allowDraft = false\n                if (Flags.deleteAfterScrollCapture()) {',
)
provider_text = replace_once(
    provider_text,
    '        pendingAction?.also { applicationScope.launch { it.invoke(result) } }',
    '''        pendingAction?.also { applicationScope.launch { it.invoke(result) } }
        val draft = request.alphaDraft ?: return
        request.alphaDraft = null
        if (!allowDraft || result.user != request.userHandle) return
        offerDraft(result, draft, checkEditor = true)
    }

    private fun draftIsCurrent(): Boolean =
        allowDraft &&
            actionsCallback.isCurrentScreenshot() &&
            !actionExecutor.viewProxy.isDismissing &&
            unlockedOwner()

    private fun offerDraft(
        result: ScreenshotSavedResult,
        draft: ScreenshotData.AlphaDraft,
        checkEditor: Boolean,
    ) {
        applicationScope.launch {
            try {
                val intent =
                    actionIntentCreator.createAddToChat(result, draft.sourcePackage, checkEditor)
                        ?: return@launch
                if (!draft.stillCurrent() || !draftIsCurrent()) return@launch
                if (intent.component?.className == AlphaScreenshotActionPolicy.EDITOR_SERVICE) {
                    val claim = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                        private var answered = false

                        override fun onReceiveResult(code: Int, data: Bundle?) {
                            if (answered) return
                            answered = true
                            if (!draftIsCurrent()) return
                            when (code) {
                                Activity.RESULT_CANCELED -> offerDraft(result, draft, checkEditor = false)
                                Activity.RESULT_OK -> actionExecutor.viewProxy.callbacks?.onTouchOutside()
                            }
                        }
                    }
                    AlphaScreenshotActionPolicy.putEditorClaim(intent, claim, draft.at)
                    context.startServiceAsUser(intent, result.user)
                } else {
                    context.startActivityAsUser(intent, result.user)
                    actionExecutor.viewProxy.callbacks?.onTouchOutside()
                }
            } catch (_: ActivityNotFoundException) {
                Log.w(TAG, "Screenshot draft target unavailable")
            } catch (_: ServiceStartNotAllowedException) {
                Log.w(TAG, "Screenshot draft editor unavailable")
            } catch (_: SecurityException) {
                Log.w(TAG, "Screenshot draft declined")
            }
        }''',
)
provider_text = replace_once(
    provider_text,
    '        result?.let { applicationScope.launch { onResult.invoke(it) } }',
    '        allowDraft = false\n        result?.let { applicationScope.launch { onResult.invoke(it) } }',
)
edit(provider_path, provider_text)

add(
    SYSUI + 'res/values/alpha_screenshot_action.xml',
    '''<?xml version="1.0" encoding="utf-8"?>
<resources>
    <bool name="config_alpha_screenshot_action_enabled">false</bool>
</resources>
''',
)

OUT.mkdir(parents=True, exist_ok=True)
for row in INPUTS['files']:
    relative = safe_relative_path(row['path'], 'input path')
    target = OUT / relative
    reject_symlinks(target, DATA, 'staged path')
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes((BASE / relative).read_bytes())

patch = []
manifest_files = []
for path, (before, after) in sorted(changes.items()):
    relative = safe_relative_path(path, 'staged path')
    target = OUT / relative
    reject_symlinks(target, DATA, 'staged path')
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(after)
    patch.extend(
        difflib.unified_diff(
            (before or '').splitlines(True),
            after.splitlines(True),
            fromfile='a/' + path if before is not None else '/dev/null',
            tofile='b/' + path,
        )
    )
    manifest_files.append(
        {
            'path': path,
            'beforeSha256': sha(before.encode()) if before is not None else None,
            'afterSha256': sha(after.encode()),
        }
    )

patch_bytes = ''.join(
    line if line.endswith('\n') else line + '\n\\ No newline at end of file\n'
    for line in patch
).encode()

overlay_text = '''<?xml version="1.0" encoding="utf-8"?>
<resources>
    <bool name="config_alpha_screenshot_action_enabled">true</bool>
</resources>
'''
overlay = DATA / 'product-overlay/values/alpha-screenshot-action.xml'
reject_symlinks(overlay, DATA, 'product overlay path')
overlay.parent.mkdir(parents=True, exist_ok=True)
overlay.write_text(overlay_text)

reviewed = json.loads((ROOT / 'manifest.json').read_text())
if args.write_manifest:
    (ROOT / reviewed['patch']).write_bytes(patch_bytes)
    reviewed['patchSha256'] = sha(patch_bytes)
    reviewed['files'] = manifest_files
    reviewed.pop('identity', None)
    reviewed['productOverlay'] = {
        'path': 'product-overlay/values/alpha-screenshot-action.xml',
        'sha256': sha(overlay_text.encode()),
    }
    (ROOT / 'manifest.json').write_text(json.dumps(reviewed, indent=2) + '\n')
else:
    require(sha(patch_bytes) == reviewed['patchSha256'], 'Generated patch differs from reviewed manifest')
    require(
        sha(overlay_text.encode()) == reviewed['productOverlay']['sha256'],
        'Generated overlay differs from reviewed manifest',
    )

print(json.dumps({'files': len(changes), 'patchSHA256': sha(patch_bytes), 'compilation': 'pending'}))
