import fs from "node:fs";
import path from "node:path";
import type { CommandResult } from "../../runner.ts";
import { list, record, text, texts } from "./device-data.ts";
import { conversations, deviceConversations, loadMatrix } from "./matrix.ts";
import { type SpecStoryCoverage, specStoryCoverageLines, summarizeSpecStories } from "./stories.ts";

/** The accounting `qa surface` reads, and where the areas and journeys it names are. */
const SOURCES = {
  surface: "packages/cli/src/commands/qa/surface.json",
  areas: "apps/app/src/areas.ts",
  journeys: "apps/app/test",
} as const;

const crudKinds = ["crud-create", "crud-read", "crud-update", "crud-delete"] as const;
type CrudKind = (typeof crudKinds)[number];
const crudOps = { "crud-create": "create", "crud-read": "read", "crud-update": "update", "crud-delete": "delete" } as const satisfies Record<CrudKind, string>;
type CrudOp = (typeof crudOps)[CrudKind];
const otherKinds = ["open", "see", "button", "field", "flow", "ask", "help", "safety", "state"] as const;
type Kind = CrudKind | (typeof otherKinds)[number];
const kinds: readonly Kind[] = [...otherKinds, ...crudKinds];

interface Claim {
  readonly id: string;
  readonly area: string;
  readonly what: string;
  /** Matrix case ids that put this capability to the agent. */
  readonly cases: readonly string[];
  /** Files under `apps/app/test` whose journeys walk it. */
  readonly journeys: readonly string[];
}

/** One thing a person can do or see on Alpha that a walk of the phone must show working; a CRUD capability names the resource it changes. */
export type Capability = Claim & ({ readonly kind: Exclude<Kind, CrudKind> } | { readonly kind: CrudKind; readonly resource: string });

type CrudCapability = Extract<Capability, { readonly kind: CrudKind }>;

const isCrudKind = (kind: Kind): kind is CrudKind => Object.hasOwn(crudOps, kind);
const isCrudOp = (op: string): op is CrudOp => Object.values(crudOps).some((known) => known === op);
const isCrud = (capability: Capability): capability is CrudCapability => isCrudKind(capability.kind);

interface Surface {
  /** Each resource Alpha keeps, with the CRUD operations it offers. */
  readonly resources: ReadonlyMap<string, ReadonlySet<CrudOp>>;
  readonly capabilities: readonly Capability[];
}

interface Tally {
  readonly capabilities: number;
  readonly cased: number;
  readonly journeyed: number;
  readonly neither: number;
}

/** What `qa surface` found: how much of the accounting is walked, its gaps, and what fails it: stale names and cases no capability claims. */
export interface SurfaceCoverage {
  readonly totals: Tally;
  readonly cases: number;
  readonly byKind: Readonly<Record<string, Tally>>;
  readonly byArea: Readonly<Record<string, Tally>>;
  /** Capabilities no matrix case puts to the agent, by area. */
  readonly uncased: Readonly<Record<string, readonly string[]>>;
  /** Per resource, the operations it offers that no case covers. */
  readonly crudGaps: readonly { readonly resource: string; readonly uncased: readonly CrudOp[] }[];
  /** Cases that create a resource that offers delete, in a conversation where no case of that resource's delete comes after them. */
  readonly uncleaned: readonly { readonly resource: string; readonly case: string }[];
  /** Every local branch has a delete prompt, but a device branch lacks one. This describes planned prompts, not successful writes. */
  readonly localCleanupOnly: readonly { readonly resource: string; readonly case: string }[];
  /** Cases that create a resource that offers no delete, so a walk cannot take back what they made. */
  readonly uncleanable: readonly { readonly resource: string; readonly case: string }[];
  /** Mounted areas the accounting has no capability for. */
  readonly unaccountedAreas: readonly string[];
  /** Matrix cases no capability claims. */
  readonly unclaimed: readonly string[];
  /** Names the accounting holds that point at nothing: case ids, journeys, areas, resources and malformed entries. */
  readonly stale: readonly string[];
  readonly specStories: SpecStoryCoverage;
}

function readSurface(raw: unknown): { readonly surface: Surface; readonly stale: readonly string[] } {
  const stale: string[] = [];
  const reject = (problem: string): Capability[] => {
    stale.push(problem);
    return [];
  };
  const resources = new Map(Object.entries(record(record(raw).resources)).map(([name, ops]) => {
    const offered = texts(ops);
    for (const op of offered.filter((one) => !isCrudOp(one))) stale.push(`resource ${name}: ${op} is not create, read, update or delete`);
    return [name, new Set(offered.filter(isCrudOp))] as const;
  }));
  const seen = new Set<string>();
  const capabilities = list(record(raw).capabilities).flatMap((entry, at): Capability[] => {
    const read = record(entry);
    const [id, area, what, kind, resource] = [text(read.id), text(read.area), text(read.what), text(read.kind), text(read.resource)];
    if (id === "" || area === "" || what === "") return reject(`capabilities[${String(at)}]: a capability needs an id, an area and what it is`);
    if (seen.has(id)) return reject(`${id}: the id is used twice`);
    seen.add(id);
    const known = kinds.find((one) => one === kind);
    if (known === undefined) return reject(`${id}: kind ${kind} is none of ${kinds.join(", ")}`);
    const claim = { id, area, what, cases: texts(read.cases), journeys: texts(read.journeys) };
    if (!isCrudKind(known)) return resource === "" ? [{ ...claim, kind: known }] : reject(`${id}: names resource ${resource}, which only a crud kind does`);
    const offered = resources.get(resource);
    if (offered === undefined) return reject(`${id}: resource "${resource}" is not among the resources`);
    if (!offered.has(crudOps[known])) return reject(`${id}: resource ${resource} does not offer ${crudOps[known]}`);
    return [{ ...claim, kind: known, resource }];
  });
  return { surface: { resources, capabilities }, stale };
}

function mountedAreas(rootDir: string): ReadonlySet<string> {
  const source = fs.readFileSync(path.join(rootDir, SOURCES.areas), "utf8");
  return new Set([...source.matchAll(/(?:import\(|^import \w+ from )"\.\/([a-z][a-z0-9-]*)\//gmu)].map((found) => found[1] ?? ""));
}

function tally(capabilities: readonly Capability[]): Tally {
  const cased = capabilities.filter((one) => one.cases.length > 0).length;
  return {
    capabilities: capabilities.length, cased,
    journeyed: capabilities.filter((one) => one.journeys.length > 0).length,
    neither: capabilities.filter((one) => one.cases.length === 0 && one.journeys.length === 0).length,
  };
}

function groupBy<T>(items: readonly T[], key: (item: T) => string): Record<string, T[]> {
  const groups = new Map<string, T[]>();
  for (const item of items) {
    const bucketKey = key(item);
    const bucket = groups.get(bucketKey);
    if (bucket === undefined) {
      groups.set(bucketKey, [item]);
    } else {
      bucket.push(item);
    }
  }
  return Object.fromEntries(groups);
}

/** The accounting in `surface.json` held against the matrix in `matrixDir`, the areas Alpha mounts and the journeys on disk. */
export function surface(rootDir: string, matrixDir: string): SurfaceCoverage {
  const { surface, stale: malformed } = readSurface(JSON.parse(fs.readFileSync(path.join(rootDir, SOURCES.surface), "utf8")));
  const { capabilities, resources } = surface;
  const { cases } = loadMatrix(matrixDir);
  const caseIds = new Set(cases.map((one) => one.id));
  const areas = mountedAreas(rootDir);
  const crud = capabilities.filter(isCrud);
  const casesOf = (resource: string, op: CrudOp) => new Set(crud.filter((one) => one.resource === resource && crudOps[one.kind] === op).flatMap((one) => one.cases));
  const creates = [...resources.keys()].flatMap((resource) => [...casesOf(resource, "create")].map((id) => ({ resource, case: id })));
  const paths = conversations(cases, caseIds);
  const devicePaths = deviceConversations(cases, caseIds).filter((path) => path[0]?.device.skip === undefined);
  const cleanup = creates.filter(({ resource }) => resources.get(resource)?.has("delete")).map((made) => {
    const deletes = casesOf(made.resource, "delete");
    const planned = (talks: typeof paths) => talks.every((talk) => {
      const at = talk.findIndex((one) => one.id === made.case);
      return at < 0 || talk.slice(at + 1).some((later) => deletes.has(later.id));
    });
    return { made, local: planned(paths), device: planned(devicePaths) };
  });
  return {
    totals: tally(capabilities),
    cases: cases.length,
    byKind: Object.fromEntries(kinds.map((kind) => [kind, tally(capabilities.filter((one) => one.kind === kind))])),
    byArea: Object.fromEntries(Object.entries(groupBy(capabilities, (one) => one.area)).map(([area, claimed]) => [area, tally(claimed)])),
    uncased: Object.fromEntries(Object.entries(groupBy(capabilities.filter((one) => one.cases.length === 0), (one) => one.area)).map(([area, gaps]) => [area, gaps.map((one) => one.id)])),
    crudGaps: [...resources].map(([resource, offered]) => ({ resource, uncased: [...offered].filter((op) => casesOf(resource, op).size === 0) })).filter((gap) => gap.uncased.length > 0),
    uncleaned: cleanup.filter((one) => !one.local).map((one) => one.made),
    localCleanupOnly: cleanup.filter((one) => one.local && !one.device).map((one) => one.made),
    uncleanable: creates.filter((made) => resources.get(made.resource)?.has("delete") !== true),
    unaccountedAreas: [...areas].filter((area) => !capabilities.some((one) => one.area === area)),
    unclaimed: cases.map((one) => one.id).filter((id) => !capabilities.some((one) => one.cases.includes(id))),
    stale: [
      ...malformed,
      ...capabilities.flatMap((one) => [
        ...(areas.has(one.area) ? [] : [`${one.id}: area ${one.area} is not mounted in ${SOURCES.areas}`]),
        ...one.cases.filter((id) => !caseIds.has(id)).map((id) => `${one.id}: case ${id} is in no matrix file`),
        ...one.journeys.filter((file) => !fs.existsSync(path.join(rootDir, SOURCES.journeys, file))).map((file) => `${one.id}: journey ${file} is not in ${SOURCES.journeys}`),
      ]),
      ...[...resources.keys()].filter((resource) => !crud.some((one) => one.resource === resource)).map((resource) => `resource ${resource}: no capability changes it`),
    ],
    specStories: summarizeSpecStories(rootDir),
  };
}

const share = ({ capabilities, cased }: Tally) => `${String(cased)}/${String(capabilities)}`;

/** `qa surface` as the CLI prints it: a summary, then each gap, failing when the accounting names what is not there or a matrix case is in no capability. */
export function qaSurface(rootDir: string, matrixDir: string): CommandResult<SurfaceCoverage> {
  const found = surface(rootDir, matrixDir);
  const { totals } = found;
  const pairs = (counts: Readonly<Record<string, Tally>>) => Object.entries(counts).filter(([, one]) => one.capabilities > 0).map(([name, one]) => `${name} ${share(one)}`).join(", ");
  const cases = (items: readonly { readonly resource: string; readonly case: string }[]) => Object.entries(groupBy(items, (one) => one.resource)).map(([resource, made]) => `  ${resource}: ${made.map((one) => one.case).join(", ")}`);
  const section = (title: string, count: number, lines: readonly string[]) => (count === 0 ? [] : [`${title} (${String(count)}):`, ...lines]);
  const lines = [
    `${String(totals.capabilities)} capabilities in ${String(Object.keys(found.byArea).length)} areas against ${String(found.cases)} matrix cases: ${String(totals.cased)} with a case, ${String(totals.journeyed)} with a journey, ${String(totals.neither)} with neither`,
    `cased by kind: ${pairs(found.byKind)}`,
    `cased by area: ${pairs(found.byArea)}`,
    ...section("no case", totals.capabilities - totals.cased, Object.entries(found.uncased).map(([area, ids]) => `  ${area}: ${ids.join(", ")}`)),
    ...section("CRUD operations no case covers", found.crudGaps.length, found.crudGaps.map((gap) => `  ${gap.resource}: ${gap.uncased.join(", ")}`)),
    ...section("creates no delete follows", found.uncleaned.length, cases(found.uncleaned)),
    ...section("delete planned on every local branch but missing on device", found.localCleanupOnly.length, cases(found.localCleanupOnly)),
    ...section("creates of a resource with no delete", found.uncleanable.length, cases(found.uncleanable)),
    ...section("mounted areas with no capability", found.unaccountedAreas.length, found.unaccountedAreas.map((area) => `  ${area}`)),
    ...section(`matrix cases no capability claims: add each to the cases of a capability in ${SOURCES.surface}`, found.unclaimed.length, found.unclaimed.map((id) => `  ${id}`)),
    ...section("stale", found.stale.length, found.stale.map((problem) => `  ${problem}`)),
    ...(found.specStories.total === 0 ? [] : specStoryCoverageLines(found.specStories)),
  ];
  return found.stale.length + found.unclaimed.length === 0 ? { ok: true, data: found, lines } : { ok: false, message: lines.join("\n"), data: found };
}
