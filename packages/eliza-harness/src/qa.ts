#!/usr/bin/env node
import { randomBytes } from "node:crypto";
import fs from "node:fs";
import http, { type IncomingMessage, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { Effect } from "effect";
import { builtPack } from "./pack.ts";
import { type MailBroker, type MailLease, mailBroker, mailLease } from "./phone-mail.ts";
import { qaMail } from "./providers/gmail.ts";
import { qaMaps } from "./providers/google-maps.ts";
import { realModel } from "./serve.ts";
import { type Agent, type Cloud, type DeviceKey, startAgent, startCloud } from "./services.ts";

/**
 * What the QA lever's runs are told of the services they share: where to ask for an agent, the local cloud every agent
 * of the run calls, the one owner's device key, and the phone's own character, so a real model is given the phone's
 * system prompt. Written to `services.json` in the state directory, which only this user reads.
 */
export interface QaServices {
  readonly pid: number;
  readonly control: string;
  readonly token: string;
  readonly cloud: { readonly api: string; readonly caFile: string; readonly keyFile: string; readonly local: string; readonly model: string };
  readonly key: DeviceKey;
  /** The device key of the second owner, whose Gmail is connected over the fake mailbox `qaMail`: a conversation that asks for Gmail runs as this owner. */
  readonly mailKey: DeviceKey;
  /** `scripted`, or the real model `ALPHA_DEV_MODEL` named when the services started. */
  readonly model: string;
  /** Where each model call of the run is logged, one JSON line each, when the model is a real one. */
  readonly modelLog: string;
  /** What the lever said the services were started on (`ALPHA_QA_BUILT`): a run that finds another restarts them. */
  readonly built: string;
  readonly startedAt: number;
}

/** One agent of the QA services: a fresh process over state of its own, gone when it is stopped. */
export interface QaAgent { readonly id: string; readonly origin: string; readonly token: string }

/** The state directory of the QA services, outside the repository: `ALPHA_QA_STATE`, as the lever names it for its worktree. */
export const qaState = () => process.env.ALPHA_QA_STATE ?? path.join(os.homedir(), ".cache/alpha/qa/default");

const owner = { email: "owner@alpha.test", credits: 2_000_000_000 };
const mailOwner = "mail@alpha.test";
const idleStopMs = 45 * 60_000;

async function body(incoming: IncomingMessage): Promise<Record<string, unknown>> {
  let text = "";
  for await (const part of incoming.setEncoding("utf8")) text += part as string;
  if (text === "") return {};
  const parsed: unknown = JSON.parse(text);
  return typeof parsed === "object" && parsed !== null && !Array.isArray(parsed) ? parsed as Record<string, unknown> : {};
}

/**
 * Serve the QA services until stopped or idle: one local cloud with two signed-in, funded owners, the second with Gmail
 * connected over the fake mailbox `qaMail`, whose model is the real one `ALPHA_DEV_MODEL` names or the scripted one,
 * and an agent of the built pack for whoever asks, as the owner with Gmail where it asks for `gmail`, each over
 * fresh state in the owner's time zone, started in a few seconds and gone when its asker stops it. A start clears only
 * what the services keep in the state directory, so the lever's run records and rebuild logs beside them stay.
 */
export async function serveQa(): Promise<void> {
  const state = qaState();
  for (const owned of ["agents", "harness", "model.jsonl", "services.json"]) fs.rmSync(path.join(state, owned), { recursive: true, force: true });
  fs.mkdirSync(state, { recursive: true, mode: 0o700 });
  const real = realModel();
  const modelLog = path.join(state, "model.jsonl");
  if (real !== undefined) process.env.ALPHA_MODEL_TIMING_LOG = modelLog;
  const { character } = await builtPack();
  const cloud: Cloud = await startCloud(path.join(state, "harness"), [owner.email, mailOwner], owner.credits, real, undefined, qaMaps, { owner: mailOwner, seed: qaMail });
  const key = cloud.owners.get(owner.email);
  const mailKey = cloud.owners.get(mailOwner);
  if (key === undefined || mailKey === undefined) throw new Error(`missing device key for ${owner.email} or ${mailOwner}`);
  const phone = async (held: DeviceKey): Promise<{ readonly key: DeviceKey; readonly lease: MailLease; readonly broker: MailBroker }> => {
    if (held.lease === undefined) throw new Error("the cloud gave a QA owner no device lease for mail");
    const lease = mailLease(cloud.local, held.lease);
    return { key: held, lease, broker: await mailBroker(cloud.local, lease) };
  };
  const phones = { owner: await phone(key), mail: await phone(mailKey) };
  const phoneOf = (gmail: boolean) => (gmail ? phones.mail : phones.owner);
  const token = randomBytes(24).toString("base64url");
  const timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const agents = new Map<string, Agent>();
  let lastAsked = Date.now();
  const directory = (id: string) => path.join(state, "agents", id);
  const retire = async (id: string, agent: Agent | undefined) => {
    await agent?.stop();
    fs.rmSync(directory(id), { recursive: true, force: true });
  };
  async function started(cloudApi: string | undefined, gmail: boolean): Promise<QaAgent> {
    const id = randomBytes(6).toString("hex");
    const running = await startAgent(directory(id), cloudApi === undefined ? cloud : { ...cloud, api: cloudApi }, phoneOf(gmail).key, character, false, undefined, timeZone, phoneOf(gmail).broker.environment);
    agents.set(id, running);
    return { id, origin: running.origin, token: running.token };
  }
  const stopAll = async () => {
    await Promise.allSettled([...agents].map(([id, agent]) => retire(id, agent)));
    await Promise.allSettled([phones.owner.broker.stop(), phones.mail.broker.stop()]);
    await cloud.stop();
    fs.rmSync(path.join(state, "services.json"), { force: true });
  };
  const json = (outgoing: ServerResponse, status: number, data: unknown) => void outgoing.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(data));
  const server = http.createServer((incoming, outgoing) => void (async () => {
    if (incoming.headers.authorization !== `Bearer ${token}`) return json(outgoing, 401, { error: "unauthorized" });
    lastAsked = Date.now();
    const url = new URL(incoming.url ?? "/", "http://qa");
    if (incoming.method === "GET" && url.pathname === "/health") return json(outgoing, 200, { agents: agents.size });
    if (incoming.method === "GET" && url.pathname === "/mail-lease") return json(outgoing, 200, { access: await phoneOf(url.searchParams.get("gmail") === "true").lease.access() });
    if (incoming.method === "POST" && url.pathname === "/agents") {
      const asked = await body(incoming);
      return json(outgoing, 200, await started(typeof asked.cloudApi === "string" ? asked.cloudApi : undefined, asked.gmail === true));
    }
    const named = /^\/agents\/([a-f0-9]{12})$/.exec(url.pathname)?.[1];
    if (incoming.method === "DELETE" && named !== undefined) {
      const agent = agents.get(named);
      agents.delete(named);
      await retire(named, agent);
      return json(outgoing, 200, { stopped: agent !== undefined });
    }
    if (incoming.method === "POST" && url.pathname === "/stop") {
      json(outgoing, 200, { stopping: true });
      await stopAll();
      return void server.close(() => process.exit(0));
    }
    return json(outgoing, 404, { error: "no such route" });
  })().catch((cause: unknown) => json(outgoing, 500, { error: cause instanceof Error ? cause.message : String(cause) })));
  await new Promise<void>((done) => server.listen(0, "127.0.0.1", done));
  const services: QaServices = {
    pid: process.pid,
    control: `http://127.0.0.1:${(server.address() as AddressInfo).port}`,
    token,
    cloud: { api: cloud.api, caFile: cloud.caFile, keyFile: path.join(path.dirname(cloud.caFile), "leaf.key"), local: cloud.local, model: cloud.model },
    key,
    mailKey,
    model: real === undefined ? "scripted" : process.env.ALPHA_DEV_MODEL ?? "",
    modelLog,
    built: process.env.ALPHA_QA_BUILT ?? "",
    startedAt: Date.now(),
  };
  const staged = path.join(state, `services.${process.pid}.json`);
  fs.writeFileSync(staged, JSON.stringify(services), { mode: 0o600 });
  fs.renameSync(staged, path.join(state, "services.json"));
  const stopped = async () => { await stopAll(); process.exit(0); };
  process.once("SIGTERM", () => void stopped());
  process.once("SIGINT", () => void stopped());
  Effect.runFork(Effect.forever(Effect.andThen(Effect.sleep(60_000), Effect.promise(async () => {
    if (agents.size === 0 && Date.now() - lastAsked > idleStopMs) await stopped();
  }))));
  process.stdout.write(`QA services ready: cloud ${cloud.local}, model ${services.model}, control ${services.control}\n`);
}

if (process.argv[1] !== undefined && fs.realpathSync(process.argv[1]) === import.meta.filename) {
  await serveQa();
}
