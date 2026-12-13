// spec/app/assistant/composer.md, "Another owner or agent session drops the editor, the attachments and any send in hand"
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.os.agent.AgentDirectories;
import android.content.Context;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

final class AlphaAssistantDraftVisit {
  private static final String FIELD = "assistantDraftVisit";
  private record Launch(AlphaAgentService.Session session, Path state, int generation, String stamp) {}
  private static volatile Launch cached;

  static void describe(JSONObject status, Context app, AlphaAgentService.Session session, String verifiedPackage) {
    status.remove(FIELD);
    if (!"ai.alphacompute.native.assistant".equals(verifiedPackage) && !AlphaIpcContract.OS_OVERLAY_PACKAGE.equals(verifiedPackage)) return;
    if (session == null || !session.ownerScope().equals(status.opt("ownerScope"))
        || session.epoch() != status.optLong("epoch") || !"running".equals(status.opt("state"))) return;
    try {
      var runner = AlphaLocalAgentRunner.shared(app);
      boolean local = runner.isActive();
      var owner = local ? runner.servingOwner(session.epoch()) : AlphaAgentCredentials.cloudOwner(session.epoch());
      if (owner == null || !session.ownerScope().equals(owner.scope())) return;
      var visit = AlphaAgentCredentials.preferenceVisit(app);
      if (visit == null || !visit.scope().equals(owner.scope()) || visit.credential().isEmpty() != owner.device()) return;
      int generation = owner.device() ? visit.generation() : owner.generation();
      Path state = local ? owner.localStateDirectory(app) : app.getFilesDir().toPath().resolve("agent").resolve(owner.scope());
      var current = cached;
      if (current == null || !session.equals(current.session()) || !state.equals(current.state()) || generation != current.generation()) {
        String agent = residentId(state);
        if (agent == null) return;
        current = new Launch(session, state, generation,
            AgentDirectories.accountDigest("assistant-draft:v1:" + owner.scope() + ":" + generation, agent));
      }
      if (!session.equals(AlphaAgentService.servingSession(app))) return;
      cached = current;
      status.put(FIELD, current.stamp());
    } catch (IOException | JSONException | RuntimeException unavailable) {
      status.remove(FIELD);
    }
  }

  private static String residentId(Path state) throws IOException {
    Path file = state.resolve("agent-id");
    if (!Files.isDirectory(state.getParent(), LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(state, LinkOption.NOFOLLOW_LINKS)
        || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
    var bytes = ByteBuffer.allocate(38);
    try (var input = Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
      while (bytes.hasRemaining() && input.read(bytes) > 0) {}
    }
    if (bytes.position() != 36 && (bytes.position() != 37 || bytes.get(36) != '\n')) return null;
    String id = new String(bytes.array(), 0, 36, StandardCharsets.US_ASCII);
    return UUID.fromString(id).toString().equals(id) ? id : null;
  }

  private AlphaAssistantDraftVisit() {}
}
