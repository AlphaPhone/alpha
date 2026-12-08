package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import ai.alphacompute.ipc.AlphaSuitePolicy;
import com.getcapacitor.JSObject;
import org.junit.Test;

public final class RemoteDevicePluginLaunchTest {
    @Test public void preservesLogicalViewsAndSupportsNativeAssistantTarget() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();

        assertEquals("Notes", RemoteDevicePlugin.resolveSiblingTarget(policy, null, "Notes", null));
        assertEquals("notes", RemoteDevicePlugin.resolveSiblingTarget(policy, null, null, "notes"));
        assertEquals("Messages", RemoteDevicePlugin.resolveSiblingTarget(policy, "Messages", null, null));
        assertEquals("Phone", RemoteDevicePlugin.resolveSiblingTarget(policy, null, "Phone", null));
        assertEquals("Assistant", RemoteDevicePlugin.resolveSiblingTarget(policy, null, "Assistant", null));
        assertEquals("assistant", RemoteDevicePlugin.resolveSiblingTarget(policy, null, null, "assistant"));
        assertEquals("Browser", RemoteDevicePlugin.resolveSiblingTarget(policy, "Browser", null, null));
        assertEquals("Files", RemoteDevicePlugin.resolveSiblingTarget(policy, "Files", null, null));
    }

    @Test public void acceptsExplicitAllowlistedPackagesAndRejectsUnknownTargets() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();

        assertEquals("ai.alphacompute.notes", RemoteDevicePlugin.resolveSiblingTarget(policy, "ai.alphacompute.notes", null, null));
        assertEquals("ai.alphacompute.native.notes", RemoteDevicePlugin.resolveSiblingTarget(policy, "ai.alphacompute.native.notes", null, null));
        assertEquals("ai.alphacompute.native.assistant", RemoteDevicePlugin.resolveSiblingTarget(policy, "ai.alphacompute.native.assistant", null, null));

        assertNull(RemoteDevicePlugin.resolveSiblingTarget(policy, "com.example.untrusted", null, null));
        assertNull(RemoteDevicePlugin.resolveSiblingTarget(policy, "   ", null, null));
        assertNull(RemoteDevicePlugin.resolveSiblingTarget(policy, null, null, null));
        assertNull(RemoteDevicePlugin.resolveSiblingTarget(null, "Notes", null, null));
    }

    @Test public void preservesExtrasJsonStringWithObjectFallbackAndNullDefault() {
        JSObject fallback = new JSObject();
        fallback.put("section", "downloads");

        assertEquals(
            "{\"url\":\"https://example.org\"}",
            RemoteDevicePlugin.resolveSiblingExtrasJson("{\"url\":\"https://example.org\"}", fallback)
        );
        assertEquals(
            "{\"section\":\"downloads\"}",
            RemoteDevicePlugin.resolveSiblingExtrasJson("  ", fallback)
        );
        assertNull(RemoteDevicePlugin.resolveSiblingExtrasJson(null, null));
        assertNull(RemoteDevicePlugin.resolveSiblingExtrasJson("", null));
    }
}
