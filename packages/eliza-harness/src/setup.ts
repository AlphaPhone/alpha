import fs from "node:fs";
import http from "node:http";
import type { AddressInfo } from "node:net";
import path from "node:path";
import type { TestProject } from "vitest/node";
import { type Agent, type Cloud, type DeviceKey, characterOf, scratch, startAgent, startCloud } from "./services.ts";

/** What a journey is told of its owner: where their agent, the cloud and the scripted model answer, and their account and device key. */
export interface Owned {
  readonly agent: { readonly origin: string; readonly token: string };
  readonly cloud: { readonly local: string; readonly provider: string };
  readonly key: DeviceKey;
  readonly system: string;
  readonly granted: number;
}

declare module "vitest" {
  export interface ProvidedContext {
    /** Where this run's eliza services are asked for. */
    eliza: string;
  }
}

/** The credits each journey's owner is given: enough for its turns, and little enough that a charge shows. */
const granted = 1_000_000;
/** Below cloud-worker's `verifyPerIp` (10/min) so loopback sign-in never trips IP rate limits as journeys grow. */
const maxOwnersPerCloud = 8;
const journeys = /^(.+)\.eliza\.test\.tsx$/;
const usesHarness = /\b(?:owned|elizaOwner)\s*\(/;

export default async function setup(project: TestProject) {
  const state = scratch();
  const testDir = path.join(project.config.root, "test");
  const names = fs.readdirSync(testDir).sort().flatMap((file) => {
    const name = journeys.exec(file)?.[1];
    if (name === undefined) return [];
    return usesHarness.test(fs.readFileSync(path.join(testDir, file), "utf8")) ? [name] : [];
  });
  const email = (name: string) => `${name}@alpha.test`;
  const shardOf = new Map<string, number>();
  const shards: string[][] = [];
  for (const name of names) {
    const index = Math.floor(shardOf.size / maxOwnersPerCloud);
    shardOf.set(name, index);
    (shards[index] ??= []).push(name);
  }
  const clouds = new Map<number, Promise<Cloud>>();
  const agents = new Map<string, Agent>();
  const owners = new Map<string, Promise<Owned>>();
  const releases = new Set<Promise<void>>();
  async function owned(name: string): Promise<Owned> {
    const shard = shardOf.get(name);
    if (shard === undefined) throw new Error(`no owner ${name}: an owner is named after its journey's file, test/${name}.eliza.test.tsx`);
    let cloud = clouds.get(shard);
    if (cloud === undefined) {
      const members = shards[shard] ?? [];
      const started = startCloud(path.join(state, `cloud-${shard}`), members.map(email), granted).catch((cause: unknown) => {
        if (clouds.get(shard) === started) clouds.delete(shard);
        throw cause;
      });
      clouds.set(shard, cloud = started);
    }
    const running = await cloud;
    const key = running.owners.get(email(name));
    if (key === undefined) throw new Error(`no owner ${name}: an owner is named after its journey's file, test/${name}.eliza.test.tsx`);
    const character = characterOf(email(name));
    const agent = await startAgent(path.join(state, name), running, key, character, false);
    agents.set(name, agent);
    return { agent: { origin: agent.origin, token: agent.token }, cloud: { local: running.local, provider: running.provider }, key, system: character.system, granted };
  }
  async function release(name: string) {
    const asked = owners.get(name);
    owners.delete(name);
    await asked?.catch(() => undefined);
    const agent = agents.get(name);
    agents.delete(name);
    await agent?.stop();
  }
  const server = http.createServer((request, response) => {
    const url = new URL(request.url ?? "/", "http://setup");
    const name = url.searchParams.get("owner") ?? "";
    if (!/^[a-z][a-z0-9-]*$/.test(name)) return void response.writeHead(400).end();
    if (url.searchParams.has("held")) {
      response.writeHead(200).flushHeaders();
      response.once("close", () => {
        const released = release(name);
        releases.add(released);
        void released.finally(() => releases.delete(released));
      });
      return;
    }
    let asked = owners.get(name);
    if (!asked) {
      const pending = owned(name).catch((cause: unknown) => {
        if (owners.get(name) === pending) owners.delete(name);
        throw cause;
      });
      owners.set(name, asked = pending);
    }
    asked.then((found) => response.writeHead(200, { "content-type": "application/json" }).end(JSON.stringify(found)), (cause: unknown) => response.writeHead(500).end(String(cause)));
  });
  await new Promise<void>((done) => server.listen(0, "127.0.0.1", done));
  project.provide("eliza", `http://127.0.0.1:${(server.address() as AddressInfo).port}`);
  return async () => {
    server.close();
    await Promise.allSettled([...owners.values(), ...releases]);
    for (const agent of agents.values()) await agent.stop();
    for (const started of clouds.values()) await (await started.catch(() => undefined))?.stop();
    fs.rmSync(state, { recursive: true, force: true });
  };
}
