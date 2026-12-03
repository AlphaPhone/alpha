import fs from "node:fs";
import path from "node:path";
import { record, texts } from "./device-data.ts";
import { patternFlags, patternOf } from "./evaluate.ts";
import { type Expect, loadMatrix, type QaCase } from "./matrix.ts";

/**
 * Where each list of names a case may use is declared: eliza's device operations, as the generated union names them
 * and as each operation schema the agent registers declares its type, Alpha's agent actions, and the setup the local
 * lever seeds.
 */
const SOURCES = {
  operations: ".eliza/packages/agent/gen/agent__deviceActions__operations.ts",
  operationSchemas: ".eliza/packages/agent/src/device-actions/operation-schemas",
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

function readKnown(rootDir: string): Known {
  const source = (file: string) => fs.readFileSync(path.join(rootDir, file), "utf8");
  const wireType = /export function wireType\(t: OperationType\): string \{\s*return ([^;]+);/u.exec(source(SOURCES.operations))?.[1];
  if (wireType === undefined) throw new Error(`${SOURCES.operations} declares no wireType(); the lint reads the operation names from it`);
  const setupKeys = /export const setupKeys = \[([^\]]*)\] as const/u.exec(source(SOURCES.setup))?.[1];
  if (setupKeys === undefined) throw new Error(`${SOURCES.setup} declares no setupKeys; the lint reads the setup keys from it`);
  const actions = record(record(JSON.parse(source(SOURCES.actions))).actions);
  const schemas = fs.readdirSync(path.join(rootDir, SOURCES.operationSchemas)).filter((file) => file.endsWith(".vibe")).map((file) => source(path.join(SOURCES.operationSchemas, file)));
  return {
    operations: new Set([
      ...[...wireType.matchAll(/"([a-z][a-z0-9_]*)"/gu)].map((found) => found[1] ?? ""),
      ...schemas.flatMap((schema) => [...schema.matchAll(/type: Schema\.Literal\("([a-z][a-z0-9_]*)"\)/gu)].map((found) => found[1] ?? "")),
    ]),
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
export function lintMatrix(rootDir: string, directory: string): MatrixLint {
  const matrix = loadMatrix(directory);
  const known = readKnown(rootDir);
  return {
    cases: matrix.cases.length,
    known: { operations: known.operations.size, allowedActions: known.allowedActions.size, refusedActions: known.refusedActions.size, setupKeys: known.setupKeys.size },
    problems: [...(matrix.cases.length === 0 ? [`${directory} holds no case`] : []), ...matrix.problems, ...matrix.cases.flatMap((one) => caseProblems(one, known))],
  };
}
