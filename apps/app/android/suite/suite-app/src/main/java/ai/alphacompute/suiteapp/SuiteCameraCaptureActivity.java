package ai.alphacompute.suiteapp;

import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import com.getcapacitor.CapConfig;

public final class SuiteCameraCaptureActivity extends SuiteAppActivity {
    @Override protected void load() {
        config = new CapConfig.Builder(this)
            .setHostname(AlphaCameraCaptureHandoff.PHOTOS_CAPTURE_HOST)
            .setAndroidScheme("https")
            .setAllowMixedContent(false)
            .setResolveServiceWorkerRequests(false)
            .setLoggingEnabled(false)
            .create();
        super.load();
    }

    @Override protected boolean isCameraCaptureTask() {
        return true;
    }
}
