import { execFile, execFileSync, spawnSync } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { promisify } from "node:util";
import { describe, expect, it } from "@effect/vitest";
import { Effect } from "effect";
import { DevTrajectoryStore } from "../src/dev-trajectories.ts";
import { alone, checkout, checkoutSource, installPinned, pinBranchMembership, prepared } from "../src/checkout.ts";
import { packEntryName, packRoot, seedPreparedArtifacts, stagePackEntry, workflowWorkers } from "../src/pack.ts";
import { pinnedCheckout } from "../src/pinned.vibe";
import { startProvider } from "../src/providers/provider-routes.ts";
import { qaState } from "../src/qa.ts";
import { realModel } from "../src/serve.ts";
import { type Cloud, type RealModel, said, scratch, startCloud } from "../src/services.ts";

const repository = path.join(import.meta.dirname, "../../..");

const owner = "owner@alpha.test";
const strictTool = { type: "function", function: { name: "CALCULATE", parameters: { type: "object", properties: { expression: { type: "string" } }, required: ["expression"], additionalProperties: false }, strict: true } };
const looseTool = { type: "function", function: { name: "RESTORE_CONTEXT", parameters: { type: "object", properties: {} } } };
const called = { id: "call_1", type: "function", function: { name: "CALCULATE", arguments: "{\"expression\":\"17 * 24\"}" } };
const usage = { prompt_tokens: 40, completion_tokens: 8, total_tokens: 48 };

const question = (model: string, tools: readonly object[], stream: boolean, said: string) =>
  ({ model, messages: [{ role: "system", content: "You are Alpha." }, { role: "user", content: said }], tools, max_tokens: 64, stream });

/** Post `body` to a chat route under `token`: its status and the whole of its answer, a stream's frames included, or only its first piece when the caller `leaves` once it arrives. */
function ask(url: string, token: string, body: object, leaves = false) {
  return new Promise<{ status: number; text: string; wait?: string }>((done, fail) => {
    const asked = http.request(url, { method: "POST", headers: { "content-type": "application/json", authorization: `Bearer ${token}` } }, (answer) => {
      let text = "";
      const settle = () => done({ status: answer.statusCode ?? 0, text, wait: answer.headers["retry-after"] });
      answer.setEncoding("utf8").on("data", (part: string) => {
        text += part;
        if (!leaves) return;
        asked.destroy();
        settle();
      }).on("close", settle);
    });
    asked.on("error", fail).end(JSON.stringify(body));
  });
}

/** Ask `cloud`'s chat route as its owner's agent does, with `tools`: its status and the whole of its answer, a stream's frames included. */
function chat(cloud: Cloud, tools: readonly object[], stream: boolean, said = "what's 17 times 24") {
  return ask(`${cloud.local}/api/v1/chat/completions`, cloud.owners.get(owner)!.token, question(cloud.model, tools, stream, said));
}

/** A cloud of one funded owner over `real`, or the scripted model, given to `use` and stopped after it. */
async function withCloud<A>(real: RealModel | undefined, use: (cloud: Cloud, state: string) => Promise<A>) {
  const state = scratch();
  const cloud = await startCloud(state, [owner], 1_000_000, real);
  try {
    return await use(cloud, state);
  } finally {
    await cloud.stop();
    fs.rmSync(state, { recursive: true, force: true });
  }
}

/**
 * A model provider in place of Cerebras: what each call it was sent carried, and a tool call for an answer, streamed
 * where asked; a rate limit for the owner who says "busy", a stream cut off after its first piece for one who says "cut",
 * a stream held open after its first piece until its caller leaves for one who says "held", whose leaving `left` keeps,
 * a text answer sent one byte at a time for one who says "bytes", and a connection dropped before any answer for one who
 * says "refuse".
 */
async function startUpstream() {
  const heard: { authorization?: string; body: { model: string; stream?: boolean; messages: { content: string }[]; tools?: { function: { strict?: boolean } }[] } }[] = [];
  let leave: () => void = () => undefined;
  const left = new Promise<void>((done) => { leave = done; });
  const server = http.createServer((incoming, outgoing) => {
    let text = "";
    incoming.setEncoding("utf8").on("data", (part: string) => { text += part; }).on("end", () => {
      const body = JSON.parse(text) as (typeof heard)[number]["body"];
      heard.push({ authorization: incoming.headers.authorization, body });
      const named = { id: "chatcmpl-upstream", created: 1_790_000_000, model: body.model };
      const said = body.messages.at(-1)?.content;
      if (said === "refuse") return void incoming.socket.destroy();
      if (said === "busy") return void outgoing.writeHead(429, { "content-type": "application/json", "retry-after": "7" }).end(JSON.stringify({ message: "Too many requests", type: "too_many_requests_error", code: "request_quota_exceeded" }));
      if (said === "bytes") {
        const [type, answer] = body.stream === true
          ? ["text/event-stream", `data: ${JSON.stringify({ ...named, choices: [{ index: 0, delta: { content: "café ☕" } }] })}\n\n`]
          : ["application/json", JSON.stringify({ ...named, choices: [{ index: 0, message: { content: "café ☕" } }] })];
        outgoing.writeHead(200, { "content-type": type });
        const send = Effect.forEach(Buffer.from(answer, "utf8"), (byte) => Effect.sync(() => outgoing.write(Buffer.of(byte))).pipe(Effect.delay("1 millis")));
        return void Effect.runPromise(send).then(() => outgoing.end());
      }
      if (body.stream !== true) {
        return void outgoing.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify({ ...named, object: "chat.completion", choices: [{ index: 0, message: { role: "assistant", content: null, tool_calls: [called] }, finish_reason: "tool_calls" }], usage }));
      }
      const frame = (data: unknown) => `data: ${typeof data === "string" ? data : JSON.stringify(data)}\n\n`;
      const piece = (delta: object, finish: string | null) => frame({ ...named, object: "chat.completion.chunk", choices: [{ index: 0, delta, finish_reason: finish }] });
      outgoing.writeHead(200, { "content-type": "text/event-stream" });
      if (said === "cut") return void outgoing.write(piece({ role: "assistant", content: "17" }, null), () => outgoing.destroy());
      if (said === "held") return void outgoing.on("close", () => leave()).write(piece({ role: "assistant", content: "17" }, null));
      outgoing.end([piece({ role: "assistant", tool_calls: [{ index: 0, ...called }] }, null), piece({}, "tool_calls"), frame({ ...named, object: "chat.completion.chunk", choices: [], usage }), frame("[DONE]")].join(""));
    });
  });
  await new Promise<void>((done) => server.listen(0, "127.0.0.1", done));
  return { baseUrl: `http://127.0.0.1:${(server.address() as AddressInfo).port}/v1`, heard, left, stop: () => new Promise<void>((done) => server.close(() => done())) };
}

/** Every file under `directory` whose bytes hold `secret`. */
const holding = (directory: string, secret: string) => (fs.readdirSync(directory, { recursive: true, encoding: "utf8" }))
  .filter((file) => fs.statSync(path.join(directory, file)).isFile() && fs.readFileSync(path.join(directory, file)).includes(secret));

describe("the eliza harness", () => {
  it("resolves shared checkout, pack, and QA cache paths from XDG_CACHE_HOME with clean fallback to ~/.cache", () => {
    const keys = ["XDG_CACHE_HOME", "ALPHA_ELIZA_DIR", "ALPHA_ELIZA_PACK_DIR", "ALPHA_QA_STATE"] as const;
    const saved = Object.fromEntries(keys.map((key) => [key, process.env[key]])) as Record<(typeof keys)[number], string | undefined>;
    const commit = "0123456789abcdef0123456789abcdef01234567";
    const lock = JSON.parse(fs.readFileSync(path.join(repository, "eliza.lock.json"), "utf8")) as { commit: string };
    const shortLock = lock.commit.slice(0, 12);
    const defaultBase = path.join(os.homedir(), ".cache");
    const customBase = path.resolve(path.sep, "var", "cache", "alpha-depot");
    const resolved = () => [checkout().root, packRoot(commit), qaState()];
    const expectedUnder = (base: string) => [
      path.join(base, "alpha", "eliza-vibestack", shortLock),
      path.join(base, "alpha", "eliza-pack", commit.slice(0, 12)),
      path.join(base, "alpha", "qa", "default"),
    ];
    try {
      for (const key of keys) delete process.env[key];
      expect(resolved()).toEqual(expectedUnder(defaultBase));

      process.env.XDG_CACHE_HOME = `  ${customBase}  `;
      expect(resolved()).toEqual(expectedUnder(customBase));

      for (const invalid of ["", "   ", "relative/cache"]) {
        process.env.XDG_CACHE_HOME = invalid;
        expect(resolved()).toEqual(expectedUnder(defaultBase));
      }

      process.env.XDG_CACHE_HOME = customBase;
      process.env.ALPHA_ELIZA_DIR = "   ";
      process.env.ALPHA_ELIZA_PACK_DIR = "   ";
      process.env.ALPHA_QA_STATE = "   ";
      expect(resolved()).toEqual(expectedUnder(customBase));

      const explicit = [
        path.resolve(path.sep, "srv", "eliza"),
        path.resolve(path.sep, "srv", "eliza-pack"),
        path.resolve(path.sep, "srv", "qa-state"),
      ];
      [process.env.ALPHA_ELIZA_DIR, process.env.ALPHA_ELIZA_PACK_DIR, process.env.ALPHA_QA_STATE] = explicit;
      expect(resolved()).toEqual(explicit);
    } finally {
      for (const key of keys) {
        const value = saved[key];
        if (value === undefined) delete process.env[key];
        else process.env[key] = value;
      }
    }
  });

  it('restores a pin whose cached commit lacks the SDK files and reuses it offline (spec/release/index.md, "Story: Build a candidate")', async () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-partial-pin-"));
    const source = path.join(dir, "source");
    const root = path.join(dir, "checkout");
    const git = (cwd: string, ...args: string[]) => execFileSync("git", args, { cwd, encoding: "utf8" }).trim();
    try {
      git(dir, "init", "-q", "-b", "develop", source);
      git(source, "config", "uploadpack.allowFilter", "true");
      fs.writeFileSync(path.join(source, "sdk"), "pinned SDK");
      git(source, "add", "sdk");
      git(source, "-c", "user.name=Alpha", "-c", "user.email=alpha@example.test", "commit", "-qm", "SDK");
      const commit = git(source, "rev-parse", "HEAD");
      git(dir, "clone", "-q", "--filter=blob:none", "--no-checkout", pathToFileURL(source).href, root);
      git(root, "remote", "set-url", "origin", path.join(dir, "unavailable"));
      expect(spawnSync("git", ["checkout", "-q", "--detach", commit], { cwd: root }).status).not.toBe(0);
      await checkoutSource({ root, commit }, source);
      expect(fs.readFileSync(path.join(root, "sdk"), "utf8")).toBe("pinned SDK");
      fs.renameSync(source, path.join(dir, "disconnected"));
      fs.rmSync(path.join(root, "sdk"));
      await checkoutSource({ root, commit }, source);
      expect(fs.readFileSync(path.join(root, "sdk"), "utf8")).toBe("pinned SDK");
      expect(git(root, "rev-parse", "HEAD")).toBe(commit);
      const pack = path.join(dir, "pack");
      await checkoutSource({ root: pack, commit }, root);
      expect(fs.readFileSync(path.join(pack, "sdk"), "utf8")).toBe("pinned SDK");
      expect(git(pack, "rev-parse", "HEAD")).toBe(commit);
    } finally {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  });

  it('retains the real develop ancestry for offline Android builds and refuses a mirror’s unmerged pin (spec/release/index.md, "Story: Build a candidate")', async () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-upstream-history-"));
    const official = path.join(dir, "official");
    const mirror = path.join(dir, "mirror");
    const upstream = { remote: pathToFileURL(official).href, branch: "develop" };
    const git = (cwd: string, ...args: string[]) => execFileSync("git", args, { cwd, encoding: "utf8" }).trim();
    const commit = (cwd: string, name: string) => {
      fs.writeFileSync(path.join(cwd, "sdk"), name);
      git(cwd, "add", "sdk");
      git(cwd, "-c", "user.name=Alpha", "-c", "user.email=alpha@example.test", "commit", "-qm", name);
      return git(cwd, "rev-parse", "HEAD");
    };
    try {
      git(dir, "init", "-q", "-b", "develop", official);
      git(official, "config", "uploadpack.allowFilter", "true");
      const previous = commit(official, "previous");
      const merged = commit(official, "merged SDK");
      commit(official, "develop advanced");
      const seed = path.join(dir, previous.slice(0, 12));
      git(dir, "clone", "-q", "--no-checkout", "--filter=tree:0", upstream.remote, seed);
      git(seed, "checkout", "-q", "--detach", merged);
      git(seed, "checkout", "-q", "--detach", previous);
      fs.mkdirSync(path.join(seed, ".alpha"));
      fs.writeFileSync(path.join(seed, ".alpha/ready.json"), JSON.stringify({ commit: previous }));
      git(dir, "clone", "-q", upstream.remote, mirror);
      const unmerged = commit(mirror, "mirror-only SDK");
      git(mirror, "update-ref", "refs/remotes/origin/develop", unmerged);
      const offline = path.join(dir, "disconnected");
      fs.renameSync(official, offline);
      const warm = { root: path.join(dir, merged.slice(0, 12)), commit: merged };
      await checkoutSource(warm, upstream.remote, upstream);
      fs.renameSync(seed, path.join(dir, "previous-cache-removed"));
      expect(pinBranchMembership(warm, upstream)).toBe("reached");
      const witness = git(warm.root, "for-each-ref", "--format=%(refname)", "refs/alpha/upstream");
      git(mirror, "update-ref", witness.replace(merged, unmerged), unmerged);
      const feature = { root: path.join(dir, "feature"), commit: unmerged };
      await checkoutSource(feature, mirror, upstream);
      git(feature.root, "update-ref", "refs/remotes/origin/develop", unmerged);
      expect(pinBranchMembership(feature, upstream)).toBe("unavailable");
      fs.renameSync(offline, official);
      expect(pinBranchMembership(feature, upstream)).toBe("absent");
      const restored = { root: path.join(dir, "cached-ready"), commit: merged };
      git(dir, "init", "-q", restored.root);
      git(restored.root, "remote", "add", "origin", upstream.remote);
      git(restored.root, "fetch", "-q", "--depth=1", upstream.remote, `+${previous}:refs/remotes/origin/develop`);
      git(restored.root, "fetch", "-q", "--depth=1", upstream.remote, merged);
      git(restored.root, "checkout", "-q", "--detach", merged);
      expect(pinBranchMembership(restored, upstream)).toBe("reached");
      fs.renameSync(official, offline);
      expect(pinBranchMembership(restored, upstream)).toBe("reached");
    } finally {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  });

  it("finds the pinned checkout built and linked as .eliza", async () => {
    const lock = JSON.parse(fs.readFileSync(path.join(repository, "eliza.lock.json"), "utf8")) as { commit: string };
    const at = prepared();
    expect(at.commit).toBe(lock.commit);
    expect(fs.realpathSync(path.join(repository, ".eliza"))).toBe(fs.realpathSync(at.root));
    expect(await Effect.runPromise(pinnedCheckout())).toEqual({ commit: lock.commit, dir: checkout().root });
  });

  it("starts eliza's cloud on a free loopback port, which answers its owner with the scripted model, repeating their own words without the agent host's notes as a tagged answer, until it is stopped", async () => {
    const state = scratch();
    try {
      const cloud = await startCloud(state, [owner], 1_000_000);
      const health = `${cloud.local}/api/public/service`;
      expect(new URL(cloud.local).hostname).toBe("127.0.0.1");
      await expect(said(health)).resolves.toBeDefined();
      const answer = await chat(cloud, [strictTool, looseTool], false);
      expect([answer.status, JSON.parse(answer.text)]).toMatchObject([200, { model: "alpha-chat", choices: [{ message: { role: "assistant", content: "[answer] You said: what's 17 times 24" }, finish_reason: "stop" }] }]);
      const noted = await chat(cloud, [strictTool, looseTool], false, "what's 17 times 24\n\nNote from the agent host, not the person:\nServer time: Wednesday, November 25, 2026 at 11:22 AM PST");
      expect(JSON.parse(noted.text)).toMatchObject({ choices: [{ message: { content: "[answer] You said: what's 17 times 24" } }] });
      await cloud.stop();
      await expect(said(health)).rejects.toThrow();
    } finally {
      fs.rmSync(state, { recursive: true, force: true });
    }
  }, 300_000);

  it("forwards its owner's calls to a real model under that model's key, with a uniform tool list, and answers with what the model said, streamed or not, its rate limit or its cut-off stream", async () => {
    const upstream = await startUpstream();
    const key = `test-upstream-${randomBytes(12).toString("hex")}`;
    try {
      const { answers, busy, cut, leaked } = await withCloud({ baseUrl: upstream.baseUrl, model: "qwen-3.8-27b", defaultMaxTokens: 40_960, key }, async (cloud, state) => {
        const answers = [await chat(cloud, [strictTool, looseTool], false), await chat(cloud, [strictTool, looseTool], true), await chat(cloud, [strictTool, strictTool], false)];
        const busy = await chat(cloud, [strictTool], false, "busy");
        const cut = await chat(cloud, [strictTool], true, "cut").then(({ status }) => status, () => "reset");
        return { answers, busy, cut, leaked: holding(state, key) };
      });
      expect(upstream.heard.slice(0, 3).map(({ authorization, body }) => ({ authorization, model: body.model, stream: body.stream === true, strict: body.tools?.map((tool) => tool.function.strict) }))).toEqual([
        { authorization: `Bearer ${key}`, model: "qwen-3.8-27b", stream: false, strict: [undefined, undefined] },
        { authorization: `Bearer ${key}`, model: "qwen-3.8-27b", stream: true, strict: [undefined, undefined] },
        { authorization: `Bearer ${key}`, model: "qwen-3.8-27b", stream: false, strict: [true, true] },
      ]);
      expect({ status: busy.status, wait: busy.wait, sent: upstream.heard.filter(({ body }) => body.messages.at(-1)?.content === "busy").length }).toEqual({ status: 429, wait: "7", sent: 2 });
      expect([200, "reset"]).toContain(cut);
      expect(answers.map(({ status }) => status)).toEqual([200, 200, 200]);
      expect(JSON.parse(answers[0].text)).toMatchObject({ model: "qwen-3.8-27b", choices: [{ message: { tool_calls: [called] }, finish_reason: "tool_calls" }] });
      expect(answers[1].text).toContain(`"arguments":${JSON.stringify(called.function.arguments)}`);
      expect(JSON.stringify(answers)).not.toContain(key);
      expect(leaked).toEqual([]);

      const model = "qwen2.5-7b-instruct";
      for (const invalid of ["http://example.org:8080/v1", "http://owner@127.0.0.1:8080/v1", "http://127.0.0.1:8080/v1?key=value"]) {
        expect(() => realModel(`${invalid}#${model}`)).toThrow();
      }
      const trajectories = new DevTrajectoryStore();
      const local = await startProvider(key, realModel(`${upstream.baseUrl}#${model}`), undefined, undefined, undefined, trajectories);
      try {
        const url = `${local.origin}/v1/chat/completions`;
        const request = question("caller-alias", [strictTool], true, "calculate");
        expect((await ask(url, "wrong", request)).status).toBe(401);
        expect((await ask(`${local.origin}/operator/model`, key, {})).status).toBe(403);
        const resident = await fetch(`${local.localInference}/v1/chat/completions`, { method: "POST", body: JSON.stringify(request) });
        expect(await resident.text()).toContain(called.function.name);
        expect(upstream.heard.at(-1)).toEqual({ authorization: undefined, body: { ...request, model } });
        expect((await ask(`${local.origin}/local/other/v1/chat/completions`, key, request)).status).toBe(404);
        expect((await ask(`${local.localInference}/operator/asked`, key, {})).status).toBe(404);
        expect((await ask(url, key, request)).text).toContain(called.function.name);
        expect(upstream.heard.at(-1)).toEqual({ authorization: undefined, body: { ...request, model } });

        const title = { type: "string", maxLength: 240 };
        const note = { type: "string", minLength: 1, default: "hello" };
        const parameters = {
          type: "object", required: ["content"], additionalProperties: false,
          examples: [{ content: "hi", maxLength: 20_000 }],
        };
        const notes = { name: "NOTES_CREATE", strict: true, description: "Create a note" };
        const tool = (properties: object) => ({ type: "function", function: { ...notes, parameters: { ...parameters, properties } } });
        const longText = question("caller-alias", [strictTool, tool({
          title,
          content: { type: "string", description: "Note body", maxLength: 20_241 },
          note: { anyOf: [{ ...note, maxLength: 20_000 }, { type: "null" }] },
        })], false, "calculate");
        expect((await ask(url, key, longText)).status).toBe(200);
        expect(upstream.heard.at(-1)?.body).toEqual({ ...longText, model, tools: [strictTool, tool({
          title,
          content: { type: "string", description: "Note body Maximum length: 20241 characters." },
          note: { anyOf: [{ ...note, description: "Maximum length: 20000 characters." }, { type: "null" }] },
        })] });
        expect(trajectories.current()?.calls.at(-1)).toMatchObject({
          model, toolsSha256: createHash("sha256").update(JSON.stringify(upstream.heard.at(-1)?.body.tools)).digest("hex"),
        });
      } finally {
        await local.stop();
      }
    } finally {
      await upstream.stop();
    }
  }, 300_000);

  it("logs each call it forwards to a real model once, as it ends: answered whole, rate limited and retried, cut off by the model, left by its caller, or dropped before an answer", async () => {
    const upstream = await startUpstream();
    const state = scratch();
    const log = path.join(state, "model.jsonl");
    const key = `test-provider-${randomBytes(12).toString("hex")}`;
    const provider = await startProvider(key, { baseUrl: upstream.baseUrl, model: "qwen-3.8-27b", defaultMaxTokens: 40_960, key: "test-upstream" }, undefined, undefined);
    const before = process.env.ALPHA_MODEL_TIMING_LOG;
    process.env.ALPHA_MODEL_TIMING_LOG = log;
    try {
      expect(provider.localInference).toBeUndefined();
      const url = `${provider.origin}/v1/chat/completions`;
      const asked = (stream: boolean, said: string, leaves = false) => ask(url, key, question("qwen-3.8-27b", [strictTool], stream, said), leaves);
      const whole = [(await asked(false, "what's 17 times 24")).status, (await asked(true, "what's 17 times 24")).status];
      const busy = (await asked(false, "busy")).status;
      const cut = await asked(true, "cut").then(({ status }) => status, () => "reset");
      const held = (await asked(true, "held", true)).status;
      await upstream.left;
      const dropped = (await asked(false, "refuse")).status;
      for (const stream of [false, true]) await asked(stream, "bytes");
      const rows = fs.readFileSync(log, "utf8").trimEnd().split("\n").map((line) => JSON.parse(line) as { status?: number; complete: boolean; said: string; called: string[] });
      expect({ whole, busy, held, dropped }).toEqual({ whole: [200, 200], busy: 429, held: 200, dropped: 502 });
      expect([200, "reset"]).toContain(cut);
      expect(rows.map(({ status, complete, said, called }) => ({ status, complete, said, called }))).toEqual([
        { status: 200, complete: true, said: "", called: ["CALCULATE"] },
        { status: 200, complete: true, said: "", called: ["CALCULATE"] },
        { status: 429, complete: true, said: "", called: [] },
        { status: 429, complete: true, said: "", called: [] },
        { status: 200, complete: false, said: "17", called: [] },
        { status: 200, complete: false, said: "17", called: [] },
        { status: undefined, complete: false, said: "", called: [] },
        { status: 200, complete: true, said: "café ☕", called: [] },
        { status: 200, complete: true, said: "café ☕", called: [] },
      ]);
    } finally {
      if (before === undefined) delete process.env.ALPHA_MODEL_TIMING_LOG;
      else process.env.ALPHA_MODEL_TIMING_LOG = before;
      await provider.stop();
      await upstream.stop();
      fs.rmSync(state, { recursive: true, force: true });
    }
  });

  it("rejects Bun commands, runtime APIs, setup and lockfiles in the active tree", () => {
    const tree = scratch();
    try {
      fs.cpSync(path.join(import.meta.dirname, "fixtures/bun"), tree, { recursive: true });
      for (const file of ["bun.lock", "apps/agent/bun.lockb", "bunfig.toml"]) {
        fs.mkdirSync(path.dirname(path.join(tree, file)), { recursive: true });
        fs.writeFileSync(path.join(tree, file), "");
      }
      execFileSync("git", ["init", "-q"], { cwd: tree });
      execFileSync("git", ["add", "-A"], { cwd: tree });

      const check = () => spawnSync(process.execPath, [path.join(import.meta.dirname, "../scripts/no-bun.ts")], { cwd: tree, encoding: "utf8" });
      const reportedFiles = (stderr: string) => stderr.trimEnd().split("\n").slice(1).map((line) => line.slice(0, line.indexOf(":"))).sort();
      const failed = check();
      expect(failed.status, failed.stderr).toBe(1);
      expect(reportedFiles(failed.stderr)).toEqual([
        ".github/workflows/ci.yml",
        "Dockerfile",
        "apps/agent/bun.lockb",
        "bun.lock",
        "bunfig.toml",
        "package.json",
        "scripts/build.sh",
        "scripts/build.sh",
        "scripts/build.sh",
        "scripts/hello.ts",
        "scripts/setup.sh",
        "scripts/setup.sh",
        "scripts/store.ts",
        "scripts/store.ts",
      ]);

      execFileSync("git", ["rm", "-qrf", ".github", "Dockerfile", "apps", "bun.lock", "bunfig.toml", "package.json", "scripts"], { cwd: tree });
      const sample = [
        fs.readFileSync(path.join(import.meta.dirname, "fixtures/bun/scripts/build.sh"), "utf8"),
        fs.readFileSync(path.join(import.meta.dirname, "fixtures/bun/scripts/store.ts"), "utf8"),
      ].join("\n");
      fs.mkdirSync(path.join(tree, "vibestack"), { recursive: true });
      for (const file of ["vibestack/doctor.ts", "vibestack/guard.ts", "vibestack/selftest.ts"]) {
        fs.writeFileSync(path.join(tree, file), sample);
      }
      execFileSync("git", ["add", "-A"], { cwd: tree });
      const passed = check();
      expect(passed.status, passed.stderr).toBe(0);
      expect(passed.stdout).toContain("No Bun commands");

      fs.writeFileSync(path.join(tree, "vibestack/other.ts"), sample);
      fs.writeFileSync(path.join(tree, "vibestack/bun.lock"), "");
      execFileSync("git", ["add", "-A"], { cwd: tree });
      const leaked = check();
      expect(leaked.status, leaked.stderr).toBe(1);
      expect(reportedFiles(leaked.stderr)).toEqual([
        "vibestack/bun.lock",
        "vibestack/other.ts",
        "vibestack/other.ts",
        "vibestack/other.ts",
        "vibestack/other.ts",
        "vibestack/other.ts",
      ]);
    } finally {
      fs.rmSync(tree, { recursive: true, force: true });
    }
  });

  it("stages the agent pack's entry package whole, with the product plugin's code, replacing the last one at once and leaving no half-written copy", () => {
    const root = scratch();
    try {
      const agent = path.join(root, "packages/agent");
      const product = path.join(root, "product");
      fs.mkdirSync(agent, { recursive: true });
      fs.mkdirSync(product, { recursive: true });
      fs.writeFileSync(path.join(product, "index.js"), "export const product = 1\n");
      fs.writeFileSync(path.join(product, "index.d.ts"), "export declare const product: 1\n");
      const pack = { commit: "0".repeat(40), root, packages: new Map([["@elizaos/agent", agent], ["other", path.join(root, "packages/other")]]) };
      const first = stagePackEntry(pack, "export const first = 1\n");
      const second = stagePackEntry(pack, "export const second = 2\n", { name: "alpha-apps", dir: product });
      const entry = path.dirname(second);
      expect(first).toBe(second);
      expect(fs.readFileSync(second, "utf8")).toBe("export const second = 2\n");
      expect(JSON.parse(fs.readFileSync(path.join(entry, "package.json"), "utf8"))).toMatchObject({ name: packEntryName, version: "0.0.0" });
      expect(fs.readdirSync(path.join(entry, "node_modules/@elizaos"))).toEqual(["agent"]);
      expect(fs.realpathSync(path.join(entry, "node_modules/@elizaos/agent"))).toBe(fs.realpathSync(agent));
      expect(fs.readdirSync(path.join(entry, "node_modules/alpha-apps")).sort()).toEqual(["index.js", "package.json"]);
      expect(fs.readdirSync(path.join(root, ".alpha")).filter((name) => name.startsWith(".pack-entry-"))).toEqual([]);
    } finally {
      fs.rmSync(root, { recursive: true, force: true });
    }
  });

  it('restores the exact runnable worker on a warm cache hit (spec/agent/index.md, "Story: Build the pack only from the pinned eliza")', async () => {
    const root = scratch();
    try {
      const sha256 = (value: string) => createHash("sha256").update(value).digest("hex");
      const program = 'process.stdout.write(require("node:fs").readFileSync(require("node:path").join(__dirname, "answer"), "utf8"))';
      for (const answer of ["first", "second"]) {
        const dist = path.join(root, "builds", answer);
        fs.mkdirSync(dist, { recursive: true });
        await workflowWorkers(dist, "same reviewed SDK").publish((output) => {
          fs.mkdirSync(output);
          const files: Record<string, string> = { "main.cjs": program, answer, "workflow-worker.json": JSON.stringify({ executable: "main.cjs", sha256: sha256(program) }) };
          if (answer === "second") files["second-only"] = "owned by the second generation";
          for (const [name, text] of Object.entries(files)) fs.writeFileSync(path.join(output, name), text);
          fs.writeFileSync(path.join(output, "manifest.json"), JSON.stringify({ files: Object.fromEntries(Object.entries(files).map(([name, text]) => [name, sha256(text)])) }));
          return Promise.resolve();
        }, () => Promise.reject(new Error("The fresh fixture already held this worker")));
      }
      const { packageManager } = JSON.parse(fs.readFileSync(path.join(repository, "package.json"), "utf8")) as { packageManager: string };
      const build = "node -e \"const chosen=fs.readFileSync('selected','utf8');fs.rmSync('dist',{force:true,recursive:true});fs.cpSync('builds/'+chosen,'dist',{recursive:true});fs.appendFileSync('executed',chosen+' ')\"";
      fs.writeFileSync(path.join(root, "package.json"), JSON.stringify({ name: "worker-restore", private: true, version: "1.0.0", packageManager, scripts: { build } }));
      fs.writeFileSync(path.join(root, "pnpm-lock.yaml"), "lockfileVersion: '9.0'\nimporters:\n  .: {}\n");
      fs.writeFileSync(path.join(root, "turbo.json"), JSON.stringify({ tasks: { build: { inputs: ["selected"], outputs: ["dist/**"] } } }));
      fs.writeFileSync(path.join(root, ".gitignore"), "dist/\n.turbo/\n");
      execFileSync("git", ["init", "-q"], { cwd: root });
      const turbo = path.join(repository, "node_modules", ".bin", "turbo");
      const restore = (answer: string) => {
        fs.writeFileSync(path.join(root, "selected"), answer);
        execFileSync(turbo, ["run", "build", "--cache=local:rw"], { cwd: root, env: { ...process.env, TURBO_FORCE: "false" }, stdio: "pipe" });
      };
      const workers = workflowWorkers(path.join(root, "dist"), "same reviewed SDK");
      restore("first");
      const first = workers.read();
      restore("second");
      const active = workers.read();
      expect(fs.existsSync(first.runtimeDir)).toBe(false);
      restore("first");
      expect(fs.readFileSync(path.join(root, "executed"), "utf8")).toBe("first second ");
      const restored = workers.read();
      expect(() => workflowWorkers(path.join(root, "dist"), "another SDK").read()).toThrow();
      const run = (worker: typeof active) => promisify(execFile)(process.execPath, [path.join(worker.runtimeDir, worker.executable)]);
      const observed = await Promise.all([run(active), run(restored)]);
      expect(observed.map(({ stdout }) => stdout)).toEqual(["second", "first"]);
      expect(fs.existsSync(path.join(restored.runtimeDir, "second-only"))).toBe(false);
      fs.appendFileSync(path.join(restored.runtimeDir, "manifest.json"), " ");
      expect(() => workers.read()).toThrow("manifest differs");
    } finally {
      fs.rmSync(root, { force: true, recursive: true });
    }
  }, 60_000);

  it('requires current generated modules after a best-effort install in each cold checkout (spec/agent/index.md, "Story: Build the pack only from the pinned eliza")', async () => {
    const root = scratch();
    try {
      const scripts = {
        prepare: "node -e \"if (!process.env.VIBESTACK_SKIP_PREPARE) fs.copyFileSync('model', 'input')\"",
        gen: "node -e \"fs.writeFileSync('adapter.cjs', 'module.exports = ' + JSON.parse(fs.readFileSync('input', 'utf8')))\"",
      };
      fs.writeFileSync(path.join(root, "package.json"), JSON.stringify({ name: "pinned-generation", private: true, scripts }));
      fs.writeFileSync(path.join(root, "pnpm-lock.yaml"), "lockfileVersion: '9.0'\nsettings:\n  autoInstallPeers: true\n  excludeLinksFromLockfile: false\nimporters:\n  .: {}\n");
      const model = path.join(root, "model");
      const value = () => Number(execFileSync(process.execPath, ["-p", "require('./adapter.cjs')"], { cwd: root, encoding: "utf8" }));
      fs.writeFileSync(model, "1");
      await installPinned(root, "shared");
      expect(value()).toBe(1);
      fs.writeFileSync(model, "2");
      await installPinned(root, "pack");
      expect(value()).toBe(2);
      fs.writeFileSync(model, "invalid");
      await expect(installPinned(root, "pack")).rejects.toThrow("pnpm gen failed");
      fs.rmSync(model);
      await installPinned(root, "seeded-pack");
      expect(value()).toBe(2);
    } finally {
      fs.rmSync(root, { recursive: true, force: true });
    }
  }, 60_000);

  it('rebuilds a shared checkout whose agent bundle or cloud an interrupted build left missing (spec/agent/index.md, "Story: Build the pack only from the pinned eliza")', () => {
    const dir = scratch();
    try {
      const write = (file: string, text: string) => {
        fs.mkdirSync(path.dirname(path.join(dir, file)), { recursive: true });
        fs.writeFileSync(path.join(dir, file), text);
      };
      const git = (...args: string[]) => execFileSync("git", ["-c", "user.name=Test", "-c", "user.email=test@alpha.test", ...args], { cwd: path.join(dir, "eliza"), encoding: "utf8" }).trim();
      const manifest = JSON.stringify({ type: "module", dependencies: { effect: "1.0.0" } });
      write("eliza/packages/agent/package.json", manifest);
      write("eliza/packages/agent-host/dist/src/bundle/build.js", 'import fs from "node:fs";\nexport const buildAgentBundle = async ({ outDir }) => {\n  fs.mkdirSync(outDir, { recursive: true });\n  fs.writeFileSync(`${outDir}/agent.mjs`, "");\n};\n');
      git("init", "-q", "-b", "develop");
      git("add", ".");
      git("commit", "-q", "-m", "pin");
      const commit = git("rev-parse", "HEAD");
      write("alpha/eliza.lock.json", JSON.stringify({ remote: path.join(dir, "eliza"), branch: "develop", commit }));
      write("alpha/package.json", manifest);
      write("alpha/src/checkout.ts", fs.readFileSync(path.join(import.meta.dirname, "../src/checkout.ts"), "utf8"));
      fs.symlinkSync(path.join(import.meta.dirname, "../node_modules"), path.join(dir, "alpha/node_modules"), "dir");
      write("bin/pnpm", '#!/usr/bin/env node\nconst fs = require("node:fs");\nfor (const name of process.argv.filter((arg) => arg.startsWith("@elizaos/"))) {\n  const dist = `packages/${name.slice(9)}/dist/src`;\n  fs.mkdirSync(dist, { recursive: true });\n  for (const entry of ["index.js", "agent.js", "main.js"]) fs.writeFileSync(`${dist}/${entry}`, "");\n}\n');
      fs.chmodSync(path.join(dir, "bin/pnpm"), 0o755);
      const prepareAndCheck = () => execFileSync(process.execPath, ["--input-type=module", "-e", 'const { prepare, ready } = await import(process.env.CHECKOUT); await prepare(); process.stdout.write(`ready: ${ready()}`);'], {
        encoding: "utf8",
        env: { ...process.env, ALPHA_ELIZA_DIR: "", ALPHA_ELIZA_SOURCE: path.join(dir, "eliza"), XDG_CACHE_HOME: path.join(dir, "cache"), PATH: `${path.join(dir, "bin")}${path.delimiter}${process.env.PATH}`, CHECKOUT: pathToFileURL(path.join(dir, "alpha/src/checkout.ts")).href },
      });
      expect(prepareAndCheck()).toMatch(/ready: true$/);
      for (const lost of [".alpha/agent/agent.mjs", "packages/cloud-worker/dist/src/main.js"]) {
        fs.rmSync(path.join(dir, "cache/alpha/eliza-vibestack", commit.slice(0, 12), lost));
        expect(prepareAndCheck()).toMatch(/ready: true$/);
      }
    } finally {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  }, 60_000);

  it("seeds prepared eliza dist and gen artifacts into the pack clone only when the shared checkout matches the pinned commit", () => {
    const dir = scratch();
    try {
      const shared = path.join(dir, "shared");
      const pack = path.join(dir, "pack");
      fs.mkdirSync(path.join(shared, ".alpha"), { recursive: true });
      fs.mkdirSync(path.join(shared, "dist"), { recursive: true });
      fs.mkdirSync(path.join(shared, "gen"), { recursive: true });
      fs.mkdirSync(path.join(shared, "packages/core/gen"), { recursive: true });
      fs.mkdirSync(path.join(shared, "packages/design-system/generated"), { recursive: true });
      fs.mkdirSync(path.join(shared, "vibestack/studio/dist"), { recursive: true });
      fs.mkdirSync(pack, { recursive: true });
      fs.writeFileSync(path.join(shared, "README.md"), "eliza\n");
      execFileSync("git", ["init", "-q"], { cwd: shared });
      execFileSync("git", ["add", "README.md"], { cwd: shared });
      execFileSync("git", ["-c", "user.name=Test", "-c", "user.email=test@alpha.test", "commit", "-q", "-m", "init"], { cwd: shared });
      const commit = execFileSync("git", ["rev-parse", "HEAD"], { cwd: shared, encoding: "utf8" }).trim();
      fs.writeFileSync(path.join(shared, "dist/spec.js"), "export {}\n");
      fs.writeFileSync(path.join(shared, "gen/root.ts"), "export const r = 1;\n");
      fs.writeFileSync(path.join(shared, "packages/core/gen/core.ts"), "export const c = 2;\n");
      fs.writeFileSync(path.join(shared, "packages/design-system/generated/tokens.css"), ":root {}\n");
      fs.writeFileSync(path.join(shared, "vibestack/studio/dist/index.html"), "<html></html>\n");

      expect(seedPreparedArtifacts(shared, pack, commit)).toBe(false);

      fs.writeFileSync(path.join(shared, ".alpha/ready.json"), JSON.stringify({ commit: "0".repeat(40) }));
      expect(seedPreparedArtifacts(shared, pack, commit)).toBe(false);

      fs.writeFileSync(path.join(shared, ".alpha/ready.json"), JSON.stringify({ commit }));
      expect(seedPreparedArtifacts(shared, shared, commit)).toBe(false);
      expect(seedPreparedArtifacts(shared, pack, commit)).toBe(true);
      expect(fs.readFileSync(path.join(pack, "dist/spec.js"), "utf8")).toBe("export {}\n");
      expect(fs.readFileSync(path.join(pack, "gen/root.ts"), "utf8")).toBe("export const r = 1;\n");
      expect(fs.readFileSync(path.join(pack, "packages/core/gen/core.ts"), "utf8")).toBe("export const c = 2;\n");
      expect(fs.readFileSync(path.join(pack, "packages/design-system/generated/tokens.css"), "utf8")).toBe(":root {}\n");
      expect(fs.readFileSync(path.join(pack, "vibestack/studio/dist/index.html"), "utf8")).toBe("<html></html>\n");
    } finally {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  });

  it("keeps a shared clone with its active builder even after an hour", async () => {
    const root = scratch();
    try {
      const at = { commit: "0".repeat(40), root: path.join(root, "clone") };
      const seen: string[] = [];
      const work = (name: string) => async () => {
        seen.push(`${name} in`);
        if (name === "a") {
          const started = new Date(Date.now() - 7_200_000);
          fs.utimesSync(`${at.root}.building`, started, started);
        }
        await Effect.runPromise(Effect.sleep("200 millis"));
        seen.push(`${name} out`);
        return name;
      };
      const workers = [alone(at, work("a")), alone(at, work("b"))];
      const lockKept = fs.existsSync(`${at.root}.building`);
      expect(await Promise.all(workers)).toEqual(["a", "b"]);
      expect(lockKept).toBe(true);
      expect(seen).toEqual(["a in", "a out", "b in", "b out"]);
      expect(fs.existsSync(`${at.root}.building`)).toBe(false);
    } finally {
      fs.rmSync(root, { recursive: true, force: true });
    }
  }, 60_000);
});
