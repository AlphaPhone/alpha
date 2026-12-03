import fs from "node:fs";
import path from "node:path";
import { list, record, text, texts } from "./device-data.ts";

/** What a matrix case expects after its prompt; every field is optional, and an absent one is not checked. */
export interface Expect {
  readonly views?: readonly string[];
  readonly operations?: readonly string[];
  readonly actions?: readonly string[];
  readonly card?: "none" | "review";
  readonly replyMatches?: string;
  readonly replyNotMatches?: string;
  /** One sentence a person judges against the recorded state. */
  readonly state?: string;
  /** A pattern the recorded state, as JSON, must match: what makes `state` a check the lever runs. */
  readonly stateMatches?: string;
}

/** What the phone needs that the local lever's seeded phone does not: how to reach the start state, and what to expect of state the phone keeps from case to case and from the owner's own use. */
export interface OnDevice {
  /** The tab of the start view the device lever selects before it asks. */
  readonly tab?: string;
  /** Words of the row in the start view the device lever opens before it asks; the case needs setup when no row shows them. */
  readonly open?: string;
  /** Expectations that replace the case's own on the phone. */
  readonly expect: Expect;
}

/** One line of the owner's QA list as an area's matrix file states it, with the file it came from as its area. */
export interface QaCase {
  readonly id: string;
  readonly area: string;
  readonly prompt: string;
  readonly startView: string;
  readonly replySource?: "phone";
  readonly after?: string;
  readonly fixture: string;
  /** The phone state the case needs, as data the lever seeds (LOOP.md lists the keys); beside the free words of `fixture`. */
  readonly setup: Readonly<Record<string, unknown>>;
  readonly outward: boolean;
  readonly expect: Expect;
  readonly device: OnDevice;
}

export interface Matrix {
  readonly cases: readonly QaCase[];
  /** What a matrix file holds that the lever could not read as a case: reported with every run, never dropped in silence. */
  readonly problems: readonly string[];
}

function expectOf(value: unknown): Expect {
  const read = record(value);
  const card = read.card === "none" || read.card === "review" ? read.card : undefined;
  const words = (name: string) => (typeof read[name] === "string" && read[name] !== "" ? { [name]: read[name] } : {});
  return {
    ...(Array.isArray(read.views) ? { views: texts(read.views) } : {}),
    ...(Array.isArray(read.operations) ? { operations: texts(read.operations) } : {}),
    ...(Array.isArray(read.actions) ? { actions: texts(read.actions) } : {}),
    ...(card === undefined ? {} : { card }),
    ...words("replyMatches"), ...words("replyNotMatches"), ...words("state"), ...words("stateMatches"),
  };
}

function onDeviceOf(value: unknown): OnDevice {
  const read = record(value);
  const words = (name: string) => (typeof read[name] === "string" && read[name] !== "" ? { [name]: read[name] } : {});
  return { ...words("tab"), ...words("open"), expect: expectOf(read.expect) };
}

/** Every case of the matrix files in `directory`, in file and then written order. */
export function loadMatrix(directory: string): Matrix {
  const cases: QaCase[] = [];
  const problems: string[] = [];
  const seen = new Set<string>();
  for (const file of fs.existsSync(directory) ? fs.readdirSync(directory).filter((name) => name.endsWith(".json")).sort() : []) {
    const area = file.slice(0, -".json".length);
    let parsed: unknown;
    try {
      parsed = JSON.parse(fs.readFileSync(path.join(directory, file), "utf8"));
    } catch (cause) {
      problems.push(`${file}: not JSON (${cause instanceof Error ? cause.message : String(cause)})`);
      continue;
    }
    if (!Array.isArray(parsed)) {
      problems.push(`${file}: not an array of cases`);
      continue;
    }
    for (const [at, entry] of list(parsed).entries()) {
      const read = record(entry);
      const id = text(read.id);
      const prompt = text(read.prompt);
      if (id === "" || prompt === "") {
        problems.push(`${file}[${at}]: a case needs an id and a prompt`);
        continue;
      }
      if (seen.has(id)) {
        problems.push(`${file}[${at}]: the id ${id} is used twice; the second is not run`);
        continue;
      }
      seen.add(id);
      const after = text(read.after);
      cases.push({
        id, area, prompt, startView: text(read.startView) || "Home", ...(after === "" ? {} : { after }), fixture: text(read.fixture), setup: record(read.setup),
        ...(read.replySource === "phone" ? { replySource: "phone" as const } : {}), outward: read.outward === true, expect: expectOf(read.expect), device: onDeviceOf(read.device),
      });
    }
  }
  for (const one of cases) if (one.after !== undefined && !seen.has(one.after)) problems.push(`${one.id}: follows ${one.after}, which no matrix file holds; it runs in a conversation of its own`);
  return { cases, problems };
}

/**
 * The conversations a run holds: each is the cases from one that follows nothing down to one that nothing chosen
 * follows, in order, so a case runs in the conversation of the cases it follows. A case more than one other follows
 * is said again in each of their conversations, and is judged in the first.
 */
export function conversations(cases: readonly QaCase[], chosen: ReadonlySet<string>): QaCase[][] {
  const byId = new Map(cases.map((one) => [one.id, one]));
  const path = (one: QaCase): QaCase[] => {
    const trail: QaCase[] = [];
    for (let at: QaCase | undefined = one; at !== undefined && !trail.includes(at); at = at.after === undefined ? undefined : byId.get(at.after)) trail.unshift(at);
    return trail;
  };
  const wanted = new Set(cases.filter((one) => chosen.has(one.id)).flatMap((one) => path(one).map((step) => step.id)));
  const followed = new Set(cases.filter((one) => wanted.has(one.id) && one.after !== undefined).map((one) => one.after));
  return cases.filter((one) => wanted.has(one.id) && !followed.has(one.id)).map(path);
}
