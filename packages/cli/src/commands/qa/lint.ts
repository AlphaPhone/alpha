import fs from "node:fs";
import { createRequire } from "node:module";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { record, texts } from "./device-data.ts";
import { patternFlags, patternOf } from "./evaluate.ts";
import { type Expect, loadMatrix, type QaCase } from "./matrix.ts";

/** The installed SDK registry, resident action policy and setup the QA lever seeds. */
const SOURCES = {
  operations: "@elizaos/agent deviceOperationTypes",
  actions: "apps/agent/host/policy.json",
  setup: "apps/app/test/eliza/qa/fixture.ts",
} as const;

/** The names a case may use, each read from where it is declared. */
interface Known {
  readonly operations: ReadonlySet<string>;
  readonly allowedActions: ReadonlySet<string>;
  readonly refusedActions: ReadonlySet<string>;
  readonly setupKeys: ReadonlySet<string>;
}

/** What `qa lint` found in the matrix. */
export interface MatrixLint {
  readonly cases: number;
  readonly known: Readonly<Record<keyof Known, number>>;
  readonly problems: readonly string[];
}

async function readKnown(rootDir: string): Promise<Known> {
  const source = (file: string) => fs.readFileSync(path.join(rootDir, file), "utf8");
  const agent = createRequire(path.join(rootDir, "apps/agent/package.json")).resolve("@elizaos/agent");
  const { deviceOperationTypes } = record(await import(pathToFileURL(agent).href));
  if (!Array.isArray(deviceOperationTypes) || deviceOperationTypes.length === 0 || !deviceOperationTypes.every((name): name is string => typeof name === "string" && name.length > 0)) {
    throw new Error(`${SOURCES.operations} must export the registered device operation names`);
  }
  const setupKeys = /export const setupKeys = \[([^\]]*)\] as const/u.exec(source(SOURCES.setup))?.[1];
  if (setupKeys === undefined) throw new Error(`${SOURCES.setup} declares no setupKeys; the lint reads the setup keys from it`);
  const actions = record(record(JSON.parse(source(SOURCES.actions))).actions);
  return {
    operations: new Set(deviceOperationTypes),
    allowedActions: new Set(texts(actions.allowed)),
    refusedActions: new Set(Object.keys(record(actions.refused))),
    setupKeys: new Set([...setupKeys.matchAll(/"([^"]+)"/gu)].map((found) => found[1] ?? "")),
  };
}

function expectProblems(id: string, expect: Expect, field: string, known: Known): string[] {
  const unknown = (key: string, names: readonly string[] | undefined, allowed: (name: string) => boolean, what: string) =>
    (names ?? []).filter((name) => !allowed(name)).map((name) => `${id}: ${field}.${key} names ${name}, which is ${what}`);
  const both = (wanted: readonly string[] | undefined, forbidden: readonly string[] | undefined, key: string) =>
    (wanted ?? []).filter((name) => (forbidden ?? []).includes(name)).map((name) => `${id}: ${name} is both expected and forbidden in ${field}.${key}`);
  const operation = (name: string) => known.operations.has(name);
  return [
    ...unknown("operations", expect.operations, operation, `no device operation of eliza's (${SOURCES.operations})`),
    ...unknown("forbidOperations", expect.forbidOperations, operation, `no device operation of eliza's (${SOURCES.operations})`),
    ...unknown("actions", expect.actions, (name) => known.allowedActions.has(name), `no action Alpha's agent may run (${SOURCES.actions})`),
    ...unknown("forbidActions", expect.forbidActions, (name) => known.allowedActions.has(name) || known.refusedActions.has(name), `no action Alpha's policy names (${SOURCES.actions})`),
    ...both(expect.operations, expect.forbidOperations, "operations"),
    ...both(expect.actions, expect.forbidActions, "actions"),
    ...(["replyMatches", "replyNotMatches", "stateMatches"] as const).flatMap((key) => {
      const pattern = expect[key];
      if (pattern === undefined) return [];
      try {
        patternOf(pattern, patternFlags[key]);
        return [];
      } catch (cause) {
        return [`${id}: ${field}.${key} does not compile: ${cause instanceof Error ? cause.message : String(cause)}`];
      }
    }),
  ];
}

function caseProblems(one: QaCase, known: Known): string[] {
  return [
    ...expectProblems(one.id, one.expect, "expect", known),
    ...expectProblems(one.id, one.device.expect, "device.expect", known),
    ...Object.keys(one.setup).filter((key) => !known.setupKeys.has(key)).map((key) => `${one.id}: setup names ${key}, which is no key the lever seeds (${SOURCES.setup})`),
  ];
}

/** Every problem of the matrix in `directory` a run would meet: what the loader could not read, and names, setup keys and patterns no run can match. */
export async function lintMatrix(rootDir: string, directory: string): Promise<MatrixLint> {
  const matrix = loadMatrix(directory);
  const known = await readKnown(rootDir);
  return {
    cases: matrix.cases.length,
    known: { operations: known.operations.size, allowedActions: known.allowedActions.size, refusedActions: known.refusedActions.size, setupKeys: known.setupKeys.size },
    problems: [...(matrix.cases.length === 0 ? [`${directory} holds no case`] : []), ...matrix.problems, ...matrix.cases.flatMap((one) => caseProblems(one, known))],
  };
}
