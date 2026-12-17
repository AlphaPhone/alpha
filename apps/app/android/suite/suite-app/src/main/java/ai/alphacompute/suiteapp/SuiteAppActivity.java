package ai.alphacompute.suiteapp;

import ai.alphacompute.runtime.AlphaBaseActivity;
import com.getcapacitor.Plugin;

/** Standalone Alpha app activity binding a single Alpha view flavor and its native plugins to {@link AlphaBaseActivity}. */
public class SuiteAppActivity extends AlphaBaseActivity {
    @Override protected String alphaAppId() {
        return BuildConfig.ALPHA_APP_ID;
    }

    @Override protected String alphaViewName() {
        return BuildConfig.ALPHA_VIEW;
    }

    @Override protected String alphaSurfaceMode() {
        return BuildConfig.ALPHA_SURFACE;
    }

    @Override protected void registerAppPlugins() {
        FlavorPlugins.register(this);
    }

    void registerSuitePlugin(Class<? extends Plugin> pluginClass) {
        registerPlugin(pluginClass);
    }
}
