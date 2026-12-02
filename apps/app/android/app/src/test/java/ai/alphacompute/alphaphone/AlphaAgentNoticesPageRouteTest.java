// spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Verifies AlphaAgentNoticesPlugin pages /api/notifications through the renderer route gate instead of tripping ROUTE_REFUSED on the native gate. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaAgentNoticesPageRouteTest {
 private static final String RENDERER_ROUTES = "["
  + "{\"method\":\"GET\",\"path\":\"/api/notifications\",\"query\":["
  + "{\"key\":\"nativeTransport\",\"accepts\":{\"kind\":\"pinned\",\"value\":\"true\"}},"
  + "{\"key\":\"nativeEpoch\",\"accepts\":{\"kind\":\"pattern\",\"pattern\":\"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\"}},"
  + "{\"key\":\"limit\",\"accepts\":{\"kind\":\"pattern\",\"pattern\":\"0|[1-9][0-9]{0,15}\"}},"
  + "{\"key\":\"afterSequence\",\"accepts\":{\"kind\":\"pattern\",\"pattern\":\"0|[1-9][0-9]{0,15}\"}},"
  + "{\"key\":\"throughSequence\",\"accepts\":{\"kind\":\"pattern\",\"pattern\":\"0|[1-9][0-9]{0,15}\"}}"
  + "]}]";
 private static final String NATIVE_ROUTES = "[{\"method\":\"GET\",\"path\":\"/api/alpha-runtime/scope\"}]";

 @Test public void noticePagesCrossRendererGateWhileNativeGateRefusesThem() throws Exception {
  ChannelPolicy policy = new ChannelPolicy();
  assertTrue(policy.loadRouteTable(ChannelPolicy.CallerKind.RENDERER, RENDERER_ROUTES));
  assertTrue(policy.loadRouteTable(ChannelPolicy.CallerKind.NATIVE, NATIVE_ROUTES));

  List<String> sentPaths = new ArrayList<>();
  AgentSocketClient client = new AgentSocketClient(socket -> new AgentSocketClient.Link() {
   private final ByteArrayOutputStream written = new ByteArrayOutputStream();
   @Override public OutputStream output() { return written; }
   @Override public InputStream input() throws IOException {
    try {
     JSONObject frame = new JSONObject(written.toString(StandardCharsets.UTF_8).trim());
     sentPaths.add(frame.getJSONObject("payload").getString("path"));
     JSONObject reply = new JSONObject()
      .put("id", frame.getString("id"))
      .put("ok", true)
      .put("result", new JSONObject()
       .put("status", 200)
       .put("headers", new JSONObject())
       .put("body", "{\"serviceStatus\":\"ready\",\"notifications\":[]}"));
     return new ByteArrayInputStream((reply + "\n").getBytes(StandardCharsets.UTF_8));
    } catch (Exception invalid) {
     throw new IOException(invalid);
    }
   }
   @Override public void close() {}
  }, System::nanoTime);

  AgentChannel channel = new AgentChannel(policy, client);
  assertTrue(channel.open(1, "root-token", Path.of("/tmp/agent.sock")));

  String baseline = "/api/notifications?nativeTransport=true&afterSequence=0&limit=128";
  String continuation = "/api/notifications?nativeTransport=true&afterSequence=5&nativeEpoch=00000000-0000-4000-8000-000000000001&throughSequence=10&limit=128";

  AgentChannel.Response first = AlphaAgentNoticesPlugin.requestNoticePage(channel, baseline).get(5, TimeUnit.SECONDS);
  AgentChannel.Response next = AlphaAgentNoticesPlugin.requestNoticePage(channel, continuation).get(5, TimeUnit.SECONDS);
  assertEquals(200, first.status());
  assertEquals(200, next.status());
  assertEquals(List.of(baseline, continuation), sentPaths);

  try {
   channel.request(ChannelPolicy.CallerKind.NATIVE, "GET", baseline, null).get(5, TimeUnit.SECONDS);
   fail("Expected CallerKind.NATIVE to refuse /api/notifications");
  } catch (ExecutionException expected) {
   assertTrue(expected.getCause() instanceof AgentChannel.Unanswered);
   AgentChannel.Unanswered refused = (AgentChannel.Unanswered) expected.getCause();
   assertEquals(ChannelPolicy.FailCode.ROUTE_REFUSED, refused.outcome().code());
  }
 }
}
