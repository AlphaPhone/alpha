import { execFile, spawn } from "node:child_process";
import { createHash } from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import type { AddressInfo } from "node:net";
import { promisify } from "node:util";
import { describe, expect, it } from "@effect/vitest";
import { Effect } from "effect";
import { awaitChildService, keptAgentState, said, scratch, startCloud } from "../src/services.ts";
import { qaGmail } from "../src/providers/google-gmail.ts";

describe("eliza harness services", () => {
  // spec/agent/index.md, "The wallet can be made only on a launch with the signed-in account's storage key"
  it("reopens the same developer's sealed state across simultaneous launches while keeping accounts separate", async () => {
    const state = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-custody-"));
    try {
      const account = { accountId: "owner", organizationId: "alpha" };
      const module = new URL("../src/services.ts", import.meta.url).href;
      const script = `import { keptAgentState } from ${JSON.stringify(module)};
        import { createHash } from "node:crypto";
        const { storageKey } = keptAgentState(process.argv[1], ${JSON.stringify(account)});
        process.stdout.write(createHash("sha256").update(storageKey).digest("hex"));`;
      const start = () => promisify(execFile)(process.execPath, ["--input-type=module", "-e", script, state]);
      const launches = await Promise.all([start(), start()]);
      const original = keptAgentState(state, account);
      const fingerprint = createHash("sha256").update(original.storageKey).digest("hex");
      expect(launches.map(({ stdout }) => stdout)).toEqual([fingerprint, fingerprint]);
      fs.mkdirSync(path.join(original.home, "wallet"));
      fs.writeFileSync(path.join(original.home, "wallet", "keys.sealed"), "held");
      for (const identity of [{ ...account, organizationId: "other" }, { ...account, accountId: "other" }]) {
        const separate = keptAgentState(state, identity);
        expect(separate.storageKey === original.storageKey).toBe(false);
        expect(fs.existsSync(path.join(separate.home, "wallet", "keys.sealed"))).toBe(false);
      }
      const recorded = { account: { userId: "recorded", organizationId: "alpha" } };
      fs.writeFileSync(path.join(state, "launch.json"), JSON.stringify(recorded));
      expect(keptAgentState(state, { accountId: "recorded", organizationId: "alpha" }).home).toBe(path.join(state, "agent"));
      expect(keptAgentState(state, account).home).toBe(original.home);
    } finally {
      fs.rmSync(state, { recursive: true, force: true });
    }
  });

  // spec/cloud/local.md, "Story: Check Alpha's contract on my computer"
  it("detects a stopped child and accepts only the launched agent's public health response", async () => {
    const killed = spawn(process.execPath, ["-e", 'require("node:net").createServer().listen(0, "127.0.0.1");'], {
      stdio: ["ignore", "ignore", "pipe"],
    });
    try {
      const waiting = awaitChildService(killed, "http://127.0.0.1:1/api/health", "the agent", () => "").then(
        () => "started",
        (cause: unknown) => `rejected:${cause instanceof Error ? cause.message : String(cause)}`,
      );
      killed.kill("SIGKILL");
      const outcome = await Promise.race([
        waiting,
        Effect.runPromise(Effect.sleep(2_500)).then(() => "hung"),
      ]);
      expect(outcome).toMatch(/^rejected:the agent stopped with SIGKILL:/);
    } finally {
      if (killed.exitCode === null && killed.signalCode === null) killed.kill("SIGKILL");
    }

    const health = { ready: true, runtime: "ok", agentState: "running", epoch: 73 };
    const replies = [
      { status: 200, body: { ...health, epoch: 72 } },
      { status: 200, body: { ...health, ready: false } },
      { status: 200, body: { ready: true, epoch: 73 } },
      { status: 503, body: { ready: false, phase: "bindTransport" } },
      { status: 200, body: health },
    ];
    const auth: Array<string | undefined> = [];
    const server = http.createServer((req, res) => {
      auth.push(req.headers.authorization);
      const reply = replies.shift();
      res.writeHead(reply?.status ?? 200).end(JSON.stringify(reply?.body ?? health));
    });
    await new Promise<void>((done) => server.listen(0, "127.0.0.1", done));
    const port = (server.address() as AddressInfo).port;
    const healthy = spawn(process.execPath, ["-e", 'require("node:net").createServer().listen(0, "127.0.0.1");'], {
      stdio: ["ignore", "ignore", "ignore"],
    });
    try {
      const wait = () => awaitChildService(healthy, `http://127.0.0.1:${port}/api/health`, "the agent", () => "", health.epoch);
      for (let i = 0; i < 3; i++) await expect(wait()).rejects.toThrow("without the expected agent launch");
      await expect(wait()).resolves.toBeUndefined();
      expect(replies).toHaveLength(0);
      expect(auth.every((header) => header === undefined)).toBe(true);
    } finally {
      healthy.kill("SIGKILL");
      await new Promise<void>((done) => server.close(() => done()));
    }
  });

  // spec/cloud/local.md, "Story: Check Alpha's contract on my computer"
  it("connects managed Gmail only for requested owners and serves MailAccess through the loopback device-lease broker", async () => {
    const state = scratch();
    const unconnected = "owner@alpha.test";
    const connected = "gmail@alpha.test";
    const cloud = await startCloud(state, [unconnected, connected], 5_000_000, undefined, undefined, undefined, qaGmail(Date.now(), connected), [connected]);
    try {
      const plainKey = cloud.owners.get(unconnected)!;
      const gmailKey = cloud.owners.get(connected)!;
      expect(plainKey.mailBroker).toBeDefined();
      expect(gmailKey.mailBroker).toBeDefined();

      const plainAccounts = await said<unknown[]>(`${plainKey.mailBroker!.url}/api/v1/eliza/google/accounts?side=owner`, {
        headers: { authorization: `Bearer ${plainKey.mailBroker!.token}` },
      });
      expect(plainAccounts).toEqual([]);

      const gmailAccounts = await said<{ connectionId: string; identity: { email: string } | null }[]>(`${gmailKey.mailBroker!.url}/api/v1/eliza/google/accounts?side=owner`, {
        headers: { authorization: `Bearer ${gmailKey.mailBroker!.token}` },
      });
      expect(gmailAccounts).toHaveLength(1);
      expect(gmailAccounts[0]?.identity?.email).toBe(connected);

      const grantId = gmailAccounts[0]?.connectionId ?? "";
      expect(grantId).not.toBe("");
      const today = await said<{ messages: { id: string; from: string }[] }>(
        `${gmailKey.mailBroker!.url}/api/v1/eliza/google/gmail/search?${new URLSearchParams({ side: "owner", grantId, query: "in:inbox newer_than:1d", maxResults: "25" })}`,
        { headers: { authorization: `Bearer ${gmailKey.mailBroker!.token}` } },
      );
      expect(today.messages.map((m) => m.id)).toEqual(["qa-msg-contract", "qa-msg-invoice", "qa-msg-tacos", "qa-msg-dinner"]);

      const invoice = await said<{ bodyHtmlStatus: string; bodyHtml: string | null }>(
        `${new URL(gmailKey.mailBroker!.url).origin}/cloud/api/v1/eliza/google/gmail/read?${new URLSearchParams({ grantId, messageId: "qa-msg-invoice" })}`,
        { headers: { authorization: `Bearer ${gmailKey.mailBroker!.token}` } },
      );
      expect(invoice.bodyHtmlStatus).toBe("available");
      expect(invoice.bodyHtml).toContain("$42.10");
    } finally {
      await cloud.stop();
      fs.rmSync(state, { recursive: true, force: true });
    }
  }, 180_000);
});
