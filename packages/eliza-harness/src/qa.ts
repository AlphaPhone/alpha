#!/usr/bin/env node
import { randomBytes } from "node:crypto";
import fs from "node:fs";
import http, { type IncomingMessage, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import path from "node:path";
import { Effect } from "effect";
import { alphaCacheDir } from "./checkout.ts";
import { builtPack } from "./pack.ts";
import { qaGmail } from "./providers/google-gmail.ts";
import { qaMaps } from "./providers/google-maps.ts";
import type { RunningProvider } from "./providers/shared.ts";
import { consentToSlack, slackNetwork, startQaSlack } from "./providers/slack-provider.ts";
import { realModel } from "./serve.ts";
import { type Agent, type Cloud, type DeviceKey, startAgent, startCloud } from "./services.ts";

/**
 * What the QA lever's runs are told of the services they share: where to ask for an agent, the local cloud every agent
 * of the run calls, and the one owner's device key. Each agent asked for starts with the phone's own character as the
 * built pack holds it then, so a real model is given the system prompt of the latest rebuild. Written to `services.json` in the state directory, which only this user reads.
 */
export interface QaServices {
  readonly pid: number;
  readonly control: string;
  readonly token: string;
  readonly cloud: { readonly api: string; readonly caFile: string; readonly keyFile: string; readonly local: string; readonly model: string; readonly speech?: string };
  readonly key: DeviceKey;
  /** The device key of the second owner, whose Gmail is connected over the fake mailbox `qaMail`: a conversation that asks for Gmail runs as this owner. */
  readonly mailKey: DeviceKey;
  /** The device key of the third owner, on the free plan with no credits and complimentary compute, as the owner's own phone is: a conversation that asks for `plan` runs as this owner. */
  readonly freeKey: DeviceKey;
  /** `scripted`, or the real model `ALPHA_DEV_MODEL` named when the services started. */
  readonly model: string;
  /** Where each model call of the run is logged, one JSON line each, when the model is a real one. */
  readonly modelLog: string;
  /** What the lever said the services were started on (`ALPHA_QA_BUILT`): a run that finds another restarts them. */
  readonly built: string;
  readonly startedAt: number;
}

/** One agent of the QA services: a fresh process over state of its own, gone when it is stopped. */
export interface QaAgent { readonly id: string; readonly origin: string; readonly token: string; readonly key: DeviceKey }

/**
 * What a conversation asks of its agent: `gmail`, the owner whose Gmail is connected; `plan`, the owner on the free
 * plan with zero credit balance; `slack`, signed in to the Alpha Team workspace of a Slack fake of its own (`startQaSlack`).
 */
export interface AgentAsked { readonly gmail?: boolean; readonly plan?: "free-zero-balance"; readonly slack?: boolean; readonly contactNames?: readonly string[] }

/** The state directory of the QA services, outside the repository: `ALPHA_QA_STATE`, as the lever names it for its worktree. */
export const qaState = () => alphaCacheDir("ALPHA_QA_STATE", "qa", "default");

const owner = { email: "owner@alpha.test", credits: 2_000_000_000 };
const gmailOwner = { email: "gmail@alpha.test", credits: 2_000_000_000 };
const freeOwner = "free@alpha.test";
const idleStopMs = 45 * 60_000;

async function body(incoming: IncomingMessage): Promise<Record<string, unknown>> {
  let text = "";
  for await (const part of incoming.setEncoding("utf8")) text += part as string;
  if (text === "") return {};
  const parsed: unknown = JSON.parse(text);
  return typeof parsed === "object" && parsed !== null && !Array.isArray(parsed) ? parsed as Record<string, unknown> : {};
}

/** One JSON call to `agent`'s own route `route`, under its launch token. */
async function agentSays<A>(agent: Agent, route: string, body: unknown): Promise<A> {
  const answer = await fetch(`${agent.origin}${route}`, { method: "POST", headers: { authorization: `Bearer ${agent.token}`, "content-type": "application/json" }, body: JSON.stringify(body) });
  if (!answer.ok) throw new Error(`${route} answered ${answer.status} ${(await answer.text()).slice(0, 300)}`);
  return await answer.json() as A;
}

/** Sign `agent` in to the Slack at `origin` as the owner does: Connect workspace, the browser's approval, and the agent redeeming it. */
async function signedInToSlack(agent: Agent, origin: string): Promise<void> {
  const { authorizeUrl } = await agentSays<{ authorizeUrl: string }>(agent, "/api/slack/oauth/start", {});
  await agentSays<unknown>(agent, "/api/slack/oauth/complete", await consentToSlack(origin, authorizeUrl));
}

/**
 * Serve the QA services until stopped or idle: one local cloud with three signed-in owners, two funded, the second
 * with Gmail connected over the fake mailbox `qaMail`, and the third on the free plan with zero credit balance, whose
 * model is the real one `ALPHA_DEV_MODEL` names or the scripted one, and an agent of the built pack for whoever asks,
 * as the owner `AgentAsked` names and signed in to a Slack of its own where it asks for `slack`, each over fresh state
 * in the owner's time zone, started in a few seconds and gone, with its Slack, when its asker stops it. A start clears only
 * what the services keep in the state directory, so the lever's run records and rebuild logs beside them stay.
 */
export async function serveQa(): Promise<void> {
  const state = qaState();
  for (const owned of ["agents", "harness", "model.jsonl", "services.json"]) fs.rmSync(path.join(state, owned), { recursive: true, force: true });
  fs.mkdirSync(state, { recursive: true, mode: 0o700 });
  const real = realModel();
  const modelLog = path.join(state, "model.jsonl");
  if (real !== undefined) process.env.ALPHA_MODEL_TIMING_LOG = modelLog;
  const mailbox = qaGmail(Date.now(), gmailOwner.email);
  const cloud: Cloud = await startCloud(
    path.join(state, "harness"),
    [owner.email, gmailOwner.email, freeOwner],
    owner.credits,
    real,
    { emulated: true },
    qaMaps,
    {
      ...mailbox,
      messages: [...mailbox.messages, {
        id: "qa-msg-sent-minutes", threadId: "qa-thread-sent-minutes", from: mailbox.email,
        to: ["minutes@garden.example"], subject: "Garden club minutes", bodyText: "Thanks for taking notes.",
        labels: ["SENT"], receivedAt: Date.now() - 8 * 86_400_000,
      }],
    },
    [gmailOwner.email],
    [freeOwner],
  );
  const key = cloud.owners.get(owner.email);
  if (key === undefined) throw new Error(`missing device key for ${owner.email}`);
  const gmailKey = cloud.owners.get(gmailOwner.email);
  if (gmailKey === undefined) throw new Error(`missing device key for ${gmailOwner.email}`);
  const freeKey = cloud.owners.get(freeOwner);
  if (freeKey === undefined) throw new Error(`missing device key for ${freeOwner}`);
  const token = randomBytes(24).toString("base64url");
  const timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  const agents = new Map<string, Agent>();
  const slacks = new Map<string, RunningProvider>();
  const contacts = new Map<string, { token: string; names: readonly string[] }>();
  let lastAsked = Date.now();
  const directory = (id: string) => path.join(state, "agents", id);
  const retire = async (id: string, agent: Agent | undefined) => {
    contacts.delete(id);
    await agent?.stop();
    await slacks.get(id)?.stop();
    slacks.delete(id);
    fs.rmSync(directory(id), { recursive: true, force: true });
  };
  const started = async (cloudApi: string | undefined, asked: AgentAsked): Promise<QaAgent> => {
    const id = randomBytes(6).toString("hex");
    const chosenKey = asked.plan === "free-zero-balance" ? freeKey : asked.gmail === true ? gmailKey : key;
    const { character } = await builtPack();
    const slack = asked.slack === true ? await startQaSlack(Date.now()) : undefined;
    if (slack !== undefined) slacks.set(id, slack);
    const { localInference: _localInference, ...hosted } = cloud;
    const service = asked.plan === "free-zero-balance" ? hosted : cloud;
    const contactsFixture = asked.contactNames === undefined ? undefined : {
      url: `http://127.0.0.1:${(server.address() as AddressInfo).port}/agents/${id}/contacts`,
      token: randomBytes(24).toString("base64url"),
    };
    if (contactsFixture && asked.contactNames) contacts.set(id, { token: contactsFixture.token, names: asked.contactNames });
    const running = await startAgent(directory(id), cloudApi === undefined ? service : { ...service, api: cloudApi }, chosenKey, character, false, undefined, timeZone, slack === undefined ? undefined : slackNetwork(slack.origin),
      contactsFixture === undefined ? undefined : { contactsFixture })
      .catch(async (cause: unknown) => { await retire(id, undefined); throw cause; });
    agents.set(id, running);
    if (slack !== undefined) await signedInToSlack(running, slack.origin).catch(async (cause: unknown) => { agents.delete(id); await retire(id, running); throw cause; });
    return { id, origin: running.origin, token: running.token, key: chosenKey };
  };
  const stopAll = async () => {
    await Promise.allSettled([...agents].map(([id, agent]) => retire(id, agent)));
    await cloud.stop();
    fs.rmSync(path.join(state, "services.json"), { force: true });
  };
  const json = (outgoing: ServerResponse, status: number, data: unknown) => void outgoing.writeHead(status, { "content-type": "application/json" }).end(JSON.stringify(data));
  const server = http.createServer((incoming, outgoing) => void (async () => {
    const url = new URL(incoming.url ?? "/", "http://qa");
    const search = /^\/agents\/([a-f0-9]{12})\/contacts\/search$/u.exec(url.pathname);
    if (incoming.method === "GET" && search) {
      const book = contacts.get(search[1]);
      if (!book || incoming.headers.authorization !== `Bearer ${book.token}`) return json(outgoing, 401, { error: "unauthorized" });
      const query = url.searchParams.get("q")?.trim().toLowerCase();
      const limit = Number(url.searchParams.get("limit"));
      if (!query || !Number.isInteger(limit) || limit < 1 || limit > 50) return json(outgoing, 400, { error: "invalid search" });
      const matches = book.names.flatMap((displayName, index) =>
        displayName.toLowerCase().includes(query) ? [{ id: `sys-${index + 1}`, displayName }] : []);
      return json(outgoing, 200, { ok: true, contacts: matches.slice(0, limit) });
    }
    if (incoming.headers.authorization !== `Bearer ${token}`) return json(outgoing, 401, { error: "unauthorized" });
    lastAsked = Date.now();
    if (incoming.method === "GET" && url.pathname === "/health") return json(outgoing, 200, { agents: agents.size });
    if (incoming.method === "GET" && url.pathname === "/mail-lease") return json(outgoing, 200, { access: await cloud.mailAccess(url.searchParams.get("gmail") === "true" ? gmailOwner.email : owner.email) });
    if (incoming.method === "POST" && url.pathname === "/agents") {
      const asked = await body(incoming);
      return json(outgoing, 200, await started(typeof asked.cloudApi === "string" ? asked.cloudApi : undefined, {
        ...(Array.isArray(asked.contactNames) && asked.contactNames.every((name) => typeof name === "string") ? { contactNames: asked.contactNames } : {}),
        gmail: asked.gmail === true, slack: asked.slack === true, ...(asked.plan === "free-zero-balance" ? { plan: asked.plan } : {}),
      }));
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
    cloud: {
      api: cloud.api,
      caFile: cloud.caFile,
      keyFile: path.join(path.dirname(cloud.caFile), "leaf.key"),
      local: cloud.local,
      model: cloud.model,
      ...(cloud.speech === undefined ? {} : { speech: cloud.speech }),
    },
    key,
    mailKey: gmailKey,
    freeKey,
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
