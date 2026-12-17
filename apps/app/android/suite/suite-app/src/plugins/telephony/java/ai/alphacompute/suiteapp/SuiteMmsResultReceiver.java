package ai.alphacompute.suiteapp;

import ai.eliza.plugins.messages.MmsResultReceiver;
import ai.eliza.plugins.messages.SmsRoleConfiguration;

/** Standalone {@code ROLE_SMS} MMS download and read-action receiver for {@code ai.alphacompute.messages}. */
public final class SuiteMmsResultReceiver extends MmsResultReceiver {
    @Override protected SmsRoleConfiguration configuration() {
        return SuiteTelephonyConfig.SMS_ROLE;
    }
}
