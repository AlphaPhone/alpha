package ai.alphacompute.suiteapp;

import ai.eliza.plugins.phone.TelecomDialPadActivity;

/** Standalone dial screen that shows a number handed to {@code ai.alphacompute.phone} and calls it only on the owner's press. */
public final class SuiteDialPadActivity extends TelecomDialPadActivity {
    @Override protected String title() {
        return "Alpha Phone";
    }
}
