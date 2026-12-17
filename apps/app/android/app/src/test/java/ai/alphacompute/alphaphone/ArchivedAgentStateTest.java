package ai.alphacompute.alphaphone;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class ArchivedAgentStateTest {
 @Rule public final TemporaryFolder temp = new TemporaryFolder();

 private static void writeText(Path file, String text) throws IOException {
  Files.write(file, text.getBytes(UTF_8));
 }

 private static String readText(Path file) throws IOException {
  return new String(Files.readAllBytes(file), UTF_8);
 }

 @Test public void movesWorkspaceAndArchivedRuntimeAsideUnread() throws IOException {
  Path files = temp.newFolder("files").toPath();
  Path db = files.resolve(".eliza/workspace/.elizadb");
  Files.createDirectories(db);
  writeText(db.resolve("pgdata"), "archived-pglite-bytes");

  Path agent = files.resolve("agent");
  Files.createDirectories(agent);
  writeText(agent.resolve("agent-bundle.js"), "archived-bundle");
  writeText(agent.resolve("state.json"), "{\"v\":1}");
  String accountHex = "a".repeat(64);
  Path accountDir = agent.resolve(accountHex);
  Files.createDirectories(accountDir);
  writeText(accountDir.resolve("db.sqlite"), "current-account");

  List<ArchivedAgentState.Outcome> outcomes = ArchivedAgentState.moveAside(files);
  assertFalse(outcomes.isEmpty());
  assertFalse(Files.exists(files.resolve(".eliza/workspace")));
  assertEquals("archived-pglite-bytes", readText(files.resolve("agent-legacy/eliza-workspace/.elizadb/pgdata")));
  assertFalse(Files.exists(agent.resolve("agent-bundle.js")));
  assertEquals("archived-bundle", readText(files.resolve("agent-legacy/payload/agent-bundle.js")));
  assertEquals("{\"v\":1}", readText(files.resolve("agent-legacy/payload/state.json")));
  assertTrue("Current upstream 64-hex account state directory stays untouched", Files.exists(accountDir.resolve("db.sqlite")));
 }

 @Test public void neverOverwritesExistingArchive() throws IOException {
  Path files = temp.newFolder("files").toPath();
  Path workspace = files.resolve(".eliza/workspace");
  Files.createDirectories(workspace);
  writeText(workspace.resolve("marker"), "new");
  Path existing = files.resolve("agent-legacy/eliza-workspace");
  Files.createDirectories(existing);
  writeText(existing.resolve("marker"), "kept");

  List<ArchivedAgentState.Outcome> outcomes = ArchivedAgentState.moveAside(files);
  assertEquals(1, outcomes.size());
  assertEquals(ArchivedAgentState.Move.KEPT_IN_PLACE, outcomes.get(0).move);
  assertEquals("kept", readText(existing.resolve("marker")));
  assertEquals("new", readText(workspace.resolve("marker")));
 }
}
