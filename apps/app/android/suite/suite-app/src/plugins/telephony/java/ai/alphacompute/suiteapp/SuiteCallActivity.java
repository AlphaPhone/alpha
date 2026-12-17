package ai.alphacompute.suiteapp;

import ai.eliza.plugins.phone.TelecomCallActivity;

/** Standalone native Telecom call screen for {@code ai.alphacompute.phone}. */
public final class SuiteCallActivity extends TelecomCallActivity {
    @Override protected String title() {
        return "Alpha Phone";
    }
}
