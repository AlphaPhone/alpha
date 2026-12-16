package ai.alphacompute.suiteapp;

import ai.eliza.plugins.messages.MmsWapPushReceiver;
import ai.eliza.plugins.messages.SmsRoleConfiguration;

/** Standalone {@code ROLE_SMS} MMS WAP push receiver for {@code ai.alphacompute.messages}. */
public final class SuiteMmsWapPushReceiver extends MmsWapPushReceiver {
    @Override protected SmsRoleConfiguration configuration() {
        return SuiteTelephonyConfig.SMS_ROLE;
    }
}
