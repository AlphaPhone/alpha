package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.json.JSONObject;
import org.junit.Test;

public final class RemoteCloudPluginTest {
    @Test public void parseTargetAcceptsNormalizedPathsAndDecodesQueryParameters() throws Exception {
        RemoteCloudPlugin.ParsedTarget parsed = RemoteCloudPlugin.parseTarget("/api/v1/eliza/google/gmail/search?q=hello%20world&limit=20");
        assertNotNull(parsed);
        assertEquals("/api/v1/eliza/google/gmail/search", parsed.path());
        JSONObject query = new JSONObject(parsed.queryJson());
        assertEquals("hello world", query.getString("q"));
        assertEquals("20", query.getString("limit"));
    }

    @Test public void parseTargetRejectsMalformedEncodingTraversalFragmentsAndDuplicateKeys() {
        assertNull(RemoteCloudPlugin.parseTarget(null));
        assertNull(RemoteCloudPlugin.parseTarget(""));
        assertNull(RemoteCloudPlugin.parseTarget("api/v1/user"));
        assertNull(RemoteCloudPlugin.parseTarget("/api/v1/user?q=%ZZ"));
        assertNull(RemoteCloudPlugin.parseTarget("/api/v1/user?q=%2"));
        assertNull(RemoteCloudPlugin.parseTarget("/api/v1/user#frag"));
        assertNull(RemoteCloudPlugin.parseTarget("/api/v1/user?a=1#frag"));
        assertNull(RemoteCloudPlugin.parseTarget("/api/v1/maps/../user"));
        assertNull(RemoteCloudPlugin.parseTarget("/api/v1/maps/%252e%252e/user"));
        assertNull(RemoteCloudPlugin.parseTarget("/api/v1/maps/..;/user"));
        assertNull(RemoteCloudPlugin.parseTarget("/api/v1/maps/route extra"));
        assertNull(RemoteCloudPlugin.parseTarget("/api/v1/user?a=1&a=2"));
    }
}
