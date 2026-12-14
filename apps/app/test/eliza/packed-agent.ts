import { type ChildProcess, spawn } from "node:child_process";
import { randomBytes, randomUUID } from "node:crypto";
import fs from "node:fs";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { Effect } from "effect";
import { afterAll, onTestFinished } from "vitest";

interface UdsCallAnswer {
  readonly status: number;
  readonly body: unknown;
}

interface RunningLocalAgent {
  readonly socket: string;
  readonly token: string;
  readonly exited: Promise<number | null>;
  disconnectRunner(): void;
  stop(): Promise<void>;
}

const agentPackDir = path.resolve(import.meta.dirname, "../../../agent/dist");
const scratchDirs: string[] = [];
const runnerGuard = `data:text/javascript,${encodeURIComponent(`
  import { Socket } from "node:net";
  import { isMainThread } from "node:worker_threads";
  if (isMainThread) {
    const runner = new Socket({ fd: 3, readable: true, writable: false });
    const disconnected = () => process.exit(1);
    runner.once("end", disconnected).once("error", disconnected).resume().unref();
  }
`)}`;

export function makeScratch(prefix: string): string {
  const dir = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), prefix)));
  scratchDirs.push(dir);
  return dir;
}

export function writeOfflineLaunchDocument(stateDir: string, environment: Record<string, string>): string {
  const readHostJson = (name: string) => JSON.parse(fs.readFileSync(path.join(agentPackDir, "host", name), "utf8")) as Record<string, unknown>;
  const host = readHostJson("host.json");
  const policy = readHostJson("policy.json") as { actions: { allowed: string[] }; plugins: { load: string[]; product?: string } };
  const launchFile = path.join(stateDir, "launch-local.json");
  fs.writeFileSync(
    launchFile,
    JSON.stringify({
      schema: 1,
      character: readHostJson("character.json"),
      policy: { actions: { allowed: policy.actions.allowed }, plugins: policy.plugins },
      model: { backend: "none" },
      embeddings: "none",
      persistMemory: true,
      callerRole: "owner",
      hostContextRevision: host.hostContextRevision,
      views: host.views,
      privacy: host.privacy,
      google: host.google,
      environment,
    }),
    { mode: 0o600 },
  );
  return launchFile;
}

export function startOfflineLocalAgent(stateDir: string, launchFile: string, preload?: string): RunningLocalAgent {
  const agentHome = path.join(stateDir, "agent-state");
  fs.mkdirSync(agentHome, { recursive: true, mode: 0o700 });
  const socket = path.join(stateDir, "agent.sock");
  const token = randomBytes(32).toString("base64url");
  const child: ChildProcess = spawn(
    process.execPath,
    ["--import", runnerGuard, ...(preload === undefined ? [] : ["--import", preload]),
      path.join(agentPackDir, "bundle/agent.mjs"),
      "serve", "--launch", launchFile, "--state", agentHome, "--socket", socket],
    {
      env: {
        PATH: process.env.PATH,
        HOME: agentHome,
        TMPDIR: agentHome,
        HTTP_PROXY: "http://127.0.0.1:1",
        HTTPS_PROXY: "http://127.0.0.1:1",
      },
      stdio: ["pipe", "ignore", "ignore", "pipe"],
    },
  );
  const exited = new Promise<number | null>((done) => child.once("close", (code) => done(code)));
  child.stdin?.end(`${JSON.stringify({ version: 1, token, epoch: Date.now() })}\n`);
  let stopping: Promise<void> | undefined;
  const terminate = async () => {
    if (child.exitCode === null && child.signalCode === null) {
      child.kill("SIGTERM");
      await Effect.runPromise(Effect.timeoutOption(Effect.promise(() => exited), "3 seconds"));
      if (child.exitCode === null && child.signalCode === null) child.kill("SIGKILL");
    }
    await exited;
  };
  const stop = () => stopping ??= terminate();
  onTestFinished(stop);
  const disconnectRunner = () => { child.stdio[3]?.destroy(); };
  return { socket, token, exited, stop, disconnectRunner };
}

function exchangeSocket(socket: string, frame: object, onLine: (line: Record<string, unknown>) => boolean, signal?: AbortSignal): Promise<void> {
  return new Promise((done, fail) => {
    const conn = net.createConnection({ path: socket, signal });
    let pending = "";
    conn.setEncoding("utf8");
    conn.on("connect", () => conn.write(`${JSON.stringify(frame)}\n`));
    conn.on("data", (chunk: string) => {
      pending += chunk;
      for (let end = pending.indexOf("\n"); end >= 0; end = pending.indexOf("\n")) {
        const parsed = JSON.parse(pending.slice(0, end)) as Record<string, unknown>;
        pending = pending.slice(end + 1);
        if (onLine(parsed)) {
          conn.end();
          done();
          return;
        }
      }
    });
    conn.on("error", fail);
    conn.on("close", () => fail(new Error("Agent socket closed before completion")));
  });
}

export async function agentCall(
  agent: RunningLocalAgent, method: string, route: string, body?: unknown, headers?: Readonly<Record<string, string>>,
  signal?: AbortSignal,
): Promise<UdsCallAnswer> {
  let answer: UdsCallAnswer = { status: 0, body: undefined };
  await exchangeSocket(
    agent.socket,
    {
      id: randomUUID(),
      method: "http_request",
      payload: {
        path: route,
        method,
        headers: { ...headers, authorization: `Bearer ${agent.token}`, "content-type": "application/json" },
        ...(body === undefined ? {} : { body: JSON.stringify(body) }),
      },
    },
    (line) => {
      const result = line.result as { status: number; body: string } | undefined;
      if (result === undefined) {
        answer = { status: 0, body: line.error };
      } else {
        let parsed: unknown;
        try {
          parsed = result.body === "" ? undefined : JSON.parse(result.body) as unknown;
        } catch {
          parsed = result.body;
        }
        answer = { status: result.status, body: parsed };
      }
      return true;
    },
    signal,
  );
  return answer;
}

function streamedResponse(
  agent: RunningLocalAgent, route: string, body: unknown, headers?: Readonly<Record<string, string>>,
): Promise<Response> {
  const opened = Promise.withResolvers<Response>();
  const connection = new AbortController();
  let live = true;
  let output: ReadableStreamDefaultController<Uint8Array>;
  const stream = new ReadableStream<Uint8Array>({
    start(controller) { output = controller; },
    cancel() { live = false; connection.abort(); },
  });
  void exchangeSocket(
    agent.socket,
    {
      id: randomUUID(),
      method: "http_request_stream",
      payload: {
        path: route,
        method: "POST",
        headers: { ...headers, authorization: `Bearer ${agent.token}`, "content-type": "application/json" },
        body: JSON.stringify(body),
      },
    },
    (line) => {
      if (line.stream === "response") {
        opened.resolve(new Response(stream, { status: Number(line.status), headers: { "content-type": "text/event-stream" } }));
        return false;
      }
      if (line.stream === "chunk") {
        if (live && typeof line.dataBase64 === "string") output.enqueue(Uint8Array.from(Buffer.from(line.dataBase64, "base64")));
        return false;
      }
      if (live) output.close();
      opened.reject(new Error("Packed resident ended before its response headers"));
      return true;
    },
    connection.signal,
  ).catch((failure: unknown) => {
    if (live) output.error(failure);
    opened.reject(failure);
  });
  return opened.promise;
}

export async function agentStream(
  agent: RunningLocalAgent, route: string, body: unknown, headers?: Readonly<Record<string, string>>,
): Promise<{ readonly status: number; readonly sseText: string }> {
  const response = await streamedResponse(agent, route, body, headers);
  return { status: response.status, sseText: await response.text() };
}

export async function packedAgentRequest(agent: RunningLocalAgent, request: Request): Promise<Response> {
  const url = new URL(request.url);
  const route = `${url.pathname}${url.search}`;
  const headers = Object.fromEntries(request.headers);
  const body: unknown = request.body === null ? undefined : await request.json();
  if (route.endsWith("/messages/stream")) return streamedResponse(agent, route, body, headers);
  const answer = await agentCall(agent, request.method, route, body, headers);
  return answer.body === undefined ? new Response(null, { status: answer.status }) : Response.json(answer.body, { status: answer.status });
}

export async function waitForReady(agent: RunningLocalAgent, timeoutMs = 90_000): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  let exitCode: number | null | undefined;
  void agent.exited.then((code) => { exitCode = code; });
  while (Date.now() < deadline) {
    if (exitCode !== undefined) {
      throw new Error(`Offline agent exited early with code ${exitCode}`);
    }
    const health = await Effect.runPromise(Effect.timeoutOption(
      Effect.promise((signal) => agentCall(agent, "GET", "/api/health", undefined, undefined, signal).catch(() => undefined)),
      Math.max(0, deadline - Date.now()),
    ));
    if (health._tag === "None") break;
    if (health.value?.status === 200) return;
    await Effect.runPromise(Effect.sleep("100 millis"));
  }
  throw new Error("Offline local-LLM agent did not become ready in time");
}

afterAll(() => {
  for (const dir of scratchDirs) {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});
