package ai.alphacompute.suiteapp;

import ai.eliza.plugins.messages.SmsTelephony;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Receives SMS sent and delivered callbacks for suite telephony apps. */
public final class SuiteSmsSendReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        SmsTelephony.handleCallback(this, context, intent, SuiteTelephonyConfig.CONFIGURATION);
    }
}
