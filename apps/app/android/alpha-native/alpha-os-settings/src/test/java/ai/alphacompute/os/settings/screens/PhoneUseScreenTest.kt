package ai.alphacompute.os.settings.screens

import ai.alphacompute.nativeipc.PhoneUseState
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneUseScreenTest {
    @Test
    fun controlSummaryDistinguishesTheAccessibilityServiceFromThePlatformBridge() {
        val disconnected = PhoneUseState(accessibilityActive = false, controlBridgeV2Connected = false)
        assertEquals("Open Android accessibility settings to check Alpha access", disconnected.controlSummary())
        assertEquals("Accessibility enabled", disconnected.copy(accessibilityActive = true).controlSummary())
        val connected = disconnected.copy(controlBridgeV2Connected = true)
        assertEquals("Control bridge connected", connected.controlSummary())
        assertEquals("Accessibility enabled and control bridge connected", connected.copy(accessibilityActive = true).controlSummary())
    }
}
