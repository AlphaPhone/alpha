import { execFile } from "node:child_process";
import fs from "node:fs";
import { createRequire } from "node:module";
import os from "node:os";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { promisify } from "node:util";
import { type Adb, ALPHA_PACKAGE, shellWord } from "./device-adb.ts";
import { list, record, text, texts } from "./device-data.ts";

const run = promisify(execFile);
const AGENT_LOGS = ["agent.log", "local-agent.log"].map((name) => `/data/data/${ALPHA_PACKAGE}/files/agent-runtime/${name}`);

/** One tool step the agent recorded for a turn. */
export interface TurnStep {
  readonly action: string;
  readonly outcome: string;
  readonly args: Readonly<Record<string, unknown>>;
}

/** A step's arguments as eliza's tool record stores them, a list of `[name, value]` pairs, or an older record of them. */
function stepArgs(value: unknown): Readonly<Record<string, unknown>> {
  return Array.isArray(value)
    ? Object.fromEntries(value.filter((pair): pair is [string, unknown] => Array.isArray(pair) && pair.length === 2 && typeof pair[0] === "string"))
    : record(value);
}

/** One device operation the agent proposed in a turn, and how far it got. */
export interface TurnOperation {
  readonly type: string;
  readonly proposalId: string;
  readonly phase: string;
  readonly settled: boolean;
  readonly reviewed: boolean;
  readonly operation: unknown;
  readonly result: unknown;
}

/** The agent's own record of the turn a prompt began, read from its store. */
export interface StoreTurn {
  readonly messageId: string;
  readonly viewAtAsk: string;
  readonly reply: string;
  readonly actions: readonly string[];
  readonly steps: readonly TurnStep[];
  readonly operations: readonly TurnOperation[];
  readonly failureKind: string;
  readonly modelCalls: readonly string[];
}

interface Store {
  readonly query: (sql: string, params: readonly unknown[]) => Promise<{ readonly rows: readonly unknown[] }>;
  readonly close: () => Promise<void>;
}

async function openStore(rootDir: string, dataDir: string): Promise<Store> {
  const from = createRequire(path.join(rootDir, ".eliza/packages/plugin-sql/package.json"));
  const load = async (name: string): Promise<Readonly<Record<string, unknown>>> => record(await import(pathToFileURL(from.resolve(name)).href));
  const { PGlite } = await load("@electric-sql/pglite");
  const { vector } = await load("@electric-sql/pglite/vector");
  const create: unknown = typeof PGlite === "function" ? Reflect.get(PGlite, "create") : undefined;
  if (typeof create !== "function") throw new Error("The eliza checkout's PGlite has no create(); run pnpm eliza.");
  const opened: unknown = await Reflect.apply(create, PGlite, [{ dataDir, extensions: { vector } }]);
  const { query, close } = record(opened);
  if (typeof query !== "function" || typeof close !== "function") {
    if (typeof close === "function") await Reflect.apply(close, opened, []);
    throw new Error("PGlite opened a store without query() or close().");
  }
  return {
    query: async (sql, params) => ({ rows: list(record(await Reflect.apply(query, opened, [sql, params])).rows) }),
    close: async () => {
      await Reflect.apply(close, opened, []);
    },
  };
}

/** The phone's clock, in milliseconds. */
export async function phoneNow(adb: Adb): Promise<number> {
  return Number((await adb.shell("date +%s")).trim()) * 1000;
}

/** The phone's local time of day, as minutes past midnight and as it reads, in the phone's own time zone. */
export async function phoneClock(adb: Adb): Promise<{ readonly minutes: number; readonly reads: string }> {
  const reads = (await adb.shell("date +%H:%M")).trim();
  const [hour = "", minute = ""] = reads.split(":");
  return { minutes: Number(hour) * 60 + Number(minute), reads };
}

/** The directory the running agent keeps its state in. */
export async function agentStateDir(adb: Adb): Promise<string> {
  const command = await adb.root("for p in $(pidof libeliza_node.so); do tr '\\0' ' ' < /proc/$p/cmdline; echo; done");
  const dir = / --state (\S+)/.exec(command)?.[1];
  if (dir === undefined) throw new Error("No agent runs on the phone: libeliza_node.so has no --state directory.");
  return dir;
}

/** The log the agent writes: the agent service's, or the local runtime's on an image that runs only that. */
async function agentLog(adb: Adb): Promise<string | undefined> {
  return (await adb.root(`ls ${AGENT_LOGS.join(" ")} 2>/dev/null || true`)).split("\n").map((line) => line.trim()).find((line) => line !== "");
}

/** How long the agent's log is now, in bytes. */
export async function agentLogSize(adb: Adb): Promise<number> {
  const log = await agentLog(adb);
  return log === undefined ? 0 : Number((await adb.root(`stat -c %s ${log}`)).trim()) || 0;
}

/** The agent's model and error lines written after its log was `size` bytes long, with long secrets cut. */
export async function agentLogSince(adb: Adb, size: number): Promise<readonly string[]> {
  const log = await agentLog(adb);
  if (log === undefined) return [];
  const written = await adb.root(`tail -c +${String(size + 1)} ${log}`);
  return written.split("\n").filter((line) => /AGENT:MODEL|\bError\b|refused|failureKind/.test(line))
    .map((line) => line.trim().replace(/[A-Za-z0-9_-]{40,}/g, "…").slice(0, 600)).slice(-20);
}

/** Copies the agent's store off the phone as root and reads the turn that `prompt` began at or after `since`. */
export async function readTurn(input: { readonly adb: Pick<Adb, "capture">; readonly rootDir: string; readonly stateDir: string; readonly prompt: string; readonly since: number }): Promise<StoreTurn | undefined> {
  const { adb, rootDir, stateDir, prompt, since } = input;
  using scratch = fs.mkdtempDisposableSync(path.join(os.tmpdir(), "alpha-qa-store-"));
  const archive = path.join(scratch.path, "store.tar");
  await adb.capture(`su 0 tar -C ${shellWord(stateDir)} -cf - store-v4`, archive);
  await run("tar", ["-C", scratch.path, "-xf", archive, "store-v4"]);
  const dataDir = path.join(scratch.path, "store-v4");
  if (!fs.lstatSync(dataDir).isDirectory()) throw new Error("The captured store-v4 must be a directory.");
  fs.rmSync(path.join(dataDir, "postmaster.pid"), { force: true });
  const store = await openStore(rootDir, dataDir);
  try {
    const asked = record(record((await store.query(
      "select data from device_records where collection = 'memories' and data->'content'->>'text' = $1 and data->>'entityId' <> data->>'agentId' and created_at >= $2 order by created_at desc limit 1",
      [prompt, since],
    )).rows[0]).data);
    const messageId = text(asked.id);
    if (messageId === "") return undefined;
    const replies = (await store.query("select data from device_records where collection = 'memories' and data->'content'->>'inReplyTo' = $1 order by created_at", [messageId]))
      .rows.map((row) => record(record(record(row).data).content));
    const requests = (await store.query(
      "select proposal_id, settled, reviewed, operation, result, state->'phase' as phase from device_requests where state->'origin'->>'inReplyTo' = $1 order by created_at",
      [messageId],
    )).rows.map(record);
    const logs = (await store.query(
      "select data->>'type' as type, data->'body'->>'provider' as provider from device_records where collection = 'logs' and created_at >= $1 order by created_at",
      [since],
    )).rows.map(record);
    return {
      messageId,
      viewAtAsk: text(record(record(record(asked.content).metadata).observation).view),
      reply: replies.map((content) => text(content.text)).filter((said) => said !== "").join("\n"),
      actions: [...new Set(replies.flatMap((content) => texts(content.actions)))],
      steps: replies.flatMap((content) => list(record(content.toolRecord).steps)).map(record).map((step) => ({ action: text(step.action), outcome: text(step.outcome), args: stepArgs(step.args) })),
      operations: requests.map((request) => ({
        type: text(record(request.operation).type),
        proposalId: text(request.proposal_id),
        phase: [text(record(request.phase).tag), text(record(request.phase).reported)].filter((part) => part !== "").join(" "),
        settled: request.settled === true,
        reviewed: request.reviewed === true,
        operation: request.operation,
        result: request.result,
      })),
      failureKind: replies.map((content) => text(content.failureKind)).find((kind) => kind !== "") ?? "",
      modelCalls: logs.map((log) => `${text(log.type)} ${text(log.provider)}`.trim()),
    };
  } finally {
    await store.close();
  }
}
