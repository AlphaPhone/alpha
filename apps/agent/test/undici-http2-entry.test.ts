// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { execFileSync } from "node:child_process";
import { describe, expect, it } from "vitest";
import { entrySource } from "../src/main.vibe";

describe("agent pack entry undici HTTP/2 guard", () => {
  it("disables HTTP/2 on Node's built-in undici global dispatcher before runAgentCli without bundling undici", () => {
    const source = entrySource(
      ["@elizaos/plugin-inbox"],
      [],
      { name: "alpha-apps", module: "alphaAppsModuleWith" },
    );
    const guardIndex = source.indexOf("disableUndiciHttp2()");
    const runIndex = source.indexOf("runAgentCli({");
    expect(guardIndex).toBeGreaterThan(-1);
    expect(runIndex).toBeGreaterThan(guardIndex);
    expect(source).not.toMatch(/from\s+["']undici["']/);

    const start = source.indexOf("function disableUndiciHttp2() {");
    const end = source.indexOf("\ndisableUndiciHttp2()", start);
    expect(start).toBeGreaterThan(-1);
    expect(end).toBeGreaterThan(start);
    const snippet = source.slice(start, end);

    const probe = [
      'import { createServer } from "node:http";',
      snippet,
      "const applied = disableUndiciHttp2();",
      'const dispatcher = globalThis[Symbol.for("undici.globalDispatcher.2")];',
      "let allowH2 = null;",
      "for (const sym of Object.getOwnPropertySymbols(dispatcher)) {",
      '  const val = dispatcher[sym];',
      '  if (val && typeof val === "object" && "allowH2" in val) allowH2 = val.allowH2;',
      "}",
      'const server = createServer((_req, res) => { res.writeHead(200, { "content-type": "application/json" }); res.end(JSON.stringify({ ok: true })); });',
      'await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));',
      "const addr = server.address();",
      'const resp = await fetch(`http://127.0.0.1:${addr.port}/ping`);',
      "const body = await resp.json();",
      "server.close();",
      "await dispatcher.close();",
      "process.stdout.write(JSON.stringify({ applied, allowH2, ok: body.ok }));",
    ].join("\n");

    const stdout = execFileSync(process.execPath, ["--input-type=module", "-e", probe], { encoding: "utf8" });
    expect(JSON.parse(stdout)).toEqual({ applied: true, allowH2: false, ok: true });
  });
});
