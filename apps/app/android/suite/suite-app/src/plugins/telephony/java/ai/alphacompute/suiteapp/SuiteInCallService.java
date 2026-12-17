package ai.alphacompute.suiteapp;

import ai.eliza.plugins.phone.TelecomCallConfiguration;
import ai.eliza.plugins.phone.TelecomCallService;

/** Standalone {@code ROLE_DIALER} {@link TelecomCallService} for {@code ai.alphacompute.phone}. */
public final class SuiteInCallService extends TelecomCallService {
    @Override protected TelecomCallConfiguration configuration() {
        return SuiteTelephonyConfig.CALL_CONFIG;
    }
}
