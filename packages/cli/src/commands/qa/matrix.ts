import fs from "node:fs";
import path from "node:path";
import { list, record, text, texts } from "./device-data.ts";

/** What a matrix case expects after its prompt; every field is optional, and an absent one is not checked. */
export interface Expect {
  readonly views?: readonly string[];
  readonly operations?: readonly string[];
  readonly actions?: readonly string[];
  /** Device operation types none of which may be seen: what makes "it proposes nothing" a check, where an empty `operations` asks nothing. */
  readonly forbidOperations?: readonly string[];
  /** Agent actions none of which may be seen, as `forbidOperations` is for operations. */
  readonly forbidActions?: readonly string[];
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
  /** Words of the row in the start view both levers open before they ask, as the owner's tap does; the case needs setup when no row shows them. */
  readonly open?: string;
  /** Expectations that replace the case's own on the phone. */
  readonly expect: Expect;
  /** Why the owner's own phone never hears this case, such as a yes that confirms deleting what the owner keeps there; the device lever skips it and the cases after it. */
  readonly skip?: string;
}

/** One line of the owner's QA list as an area's matrix file states it, with the file it came from as its area. */
export interface QaCase {
  readonly id: string;
  readonly area: string;
  readonly prompt: string;
  readonly startView: string;
  readonly draft?: { readonly selector: string; readonly label: string; readonly expected: string };
  readonly replySource?: "phone" | "withheld";
  readonly after?: string;
  readonly fixture: string;
  /** The phone state the case needs, as data the lever seeds (LOOP.md lists the keys); beside the free words of `fixture`. */
  readonly setup: Readonly<Record<string, unknown>>;
  readonly outward: boolean;
  readonly expect: Expect;
  readonly device: OnDevice;
}

/** What a field's value must be for the lever to read it, and how a problem names that. */
const shapes = {
  text: { fits: (value: unknown) => typeof value === "string", says: "a text" },
  names: { fits: (value: unknown) => Array.isArray(value) && value.every((one) => typeof one === "string" && one !== ""), says: "a list of non-empty texts" },
  object: { fits: (value: unknown) => typeof value === "object" && value !== null && !Array.isArray(value), says: "an object" },
  boolean: { fits: (value: unknown) => typeof value === "boolean", says: "true or false" },
  card: { fits: (value: unknown) => value === "none" || value === "review", says: "none or review" },
  source: { fits: (value: unknown) => value === "phone" || value === "withheld", says: "phone or withheld" },
} as const;

type Shape = keyof typeof shapes;

/** Every field a matrix case may state and its shape, so a field the lever does not read, or reads as nothing, is reported rather than ignored. */
export const caseFields: { readonly [Field in Exclude<keyof QaCase, "area">]-?: Shape } = {
  id: "text", prompt: "text", startView: "text", draft: "text", replySource: "source", after: "text", fixture: "text", setup: "object", outward: "boolean", expect: "object", device: "object",
};

/** Every field a case's `device` may state, and its shape. */
export const deviceFields: { readonly [Field in keyof OnDevice]-?: Shape } = { tab: "text", open: "text", expect: "object", skip: "text" };

/** Every field a case's `expect` may state, and its shape. */
export const expectFields: { readonly [Field in keyof Expect]-?: Shape } = {
  views: "names", operations: "names", actions: "names", forbidOperations: "names", forbidActions: "names", card: "card",
  replyMatches: "text", replyNotMatches: "text", state: "text", stateMatches: "text",
};

function misread(fields: Readonly<Record<string, Shape>>, value: Readonly<Record<string, unknown>>, prefix: string): string[] {
  return Object.entries(value).flatMap(([key, field]) => {
    const shape = Object.hasOwn(fields, key) ? fields[key] : undefined;
    if (shape === undefined) return [`${prefix}${key}, no field it reads`];
    return shapes[shape].fits(field) ? [] : [`${prefix}${key}, which is not ${shapes[shape].says}`];
  });
}

export interface Matrix {
  readonly cases: readonly QaCase[];
  /** What a matrix file holds that the lever could not read as a case: reported with every run, never dropped in silence. */
  readonly problems: readonly string[];
}

function expectOf(value: unknown): Expect {
  const read = record(value);
  const card = read.card === "none" || read.card === "review" ? read.card : undefined;
  const lists = (name: "views" | "operations" | "actions" | "forbidOperations" | "forbidActions") => (Array.isArray(read[name]) ? { [name]: texts(read[name]) } : {});
  const words = (name: string) => (typeof read[name] === "string" && read[name] !== "" ? { [name]: read[name] } : {});
  return {
    ...lists("views"), ...lists("operations"), ...lists("actions"), ...lists("forbidOperations"), ...lists("forbidActions"),
    ...(card === undefined ? {} : { card }),
    ...words("replyMatches"), ...words("replyNotMatches"), ...words("state"), ...words("stateMatches"),
  };
}

function onDeviceOf(value: unknown): OnDevice {
  const read = record(value);
  const words = (name: string) => (typeof read[name] === "string" && read[name] !== "" ? { [name]: read[name] } : {});
  return { ...words("tab"), ...words("open"), ...words("skip"), expect: expectOf(read.expect) };
}

/**
 * The cases a command chooses: each id `only` lists, comma-separated, or else every case of `area`, or of the matrix.
 * An id no case holds is returned with the nearest ids, so a mistyped list is refused rather than run short.
 */
export function pickCases(
  cases: readonly QaCase[],
  filter: { readonly area?: string; readonly areas?: readonly string[]; readonly only?: string },
): { readonly picked: readonly QaCase[]; readonly unknown: readonly string[] } {
  if (filter.only === undefined) {
    if (filter.areas !== undefined) {
      const allowed = new Set(filter.areas);
      return { picked: cases.filter((one) => allowed.has(one.area)), unknown: [] };
    }
    return { picked: cases.filter((one) => filter.area === undefined || one.area === filter.area), unknown: [] };
  }
  const ids = new Set(filter.only.split(",").map((id) => id.trim()).filter((id) => id !== ""));
  const known = new Set(cases.map((one) => one.id));
  const near = (id: string) => cases.map((one) => one.id).filter((other) => other.includes(id.split(".").at(-1) ?? id)).slice(0, 8);
  return {
    picked: cases.filter((one) => ids.has(one.id)),
    unknown: [...ids].filter((id) => !known.has(id)).map((id) => `${id}${near(id).length === 0 ? "" : ` (near: ${near(id).join(", ")})`}`),
  };
}

/**
 * The time of day a case's `fixture` asks for, as a clause "local time is before|after H:MM AM|PM": the clause, and
 * whether it holds at a clock reading of `minutes` past midnight; undefined where the fixture asks for none.
 */
export function clockClause(fixture: string): { readonly clause: string; readonly holds: (minutes: number) => boolean } | undefined {
  const found = /local time is (before|after) (\d{1,2}):(\d{2}) ?([AP]M)/i.exec(fixture);
  if (found === null) return undefined;
  const [clause, side = "", hour = "", minute = "", half = ""] = found;
  const at = ((Number(hour) % 12) + (half.toUpperCase() === "PM" ? 12 : 0)) * 60 + Number(minute);
  return { clause, holds: (minutes) => (minutes >= at) === (side.toLowerCase() === "after") };
}

/** The directory of matrix files a command reads: `--matrix` from where it was run, or the lever's own. */
export function matrixDirectory(rootDir: string, cwd: string, flag: string | undefined): string {
  return flag === undefined ? path.join(rootDir, "packages/cli/src/commands/qa/matrix") : path.resolve(cwd, flag);
}

/** Only the named launcher inputs of these forms can be compared to an empty draft or a literal word of the prompt. */
const drafts = new Map<string, readonly [string, string]>([
  ["Browser", ['header[data-alpha-suite-layer="browser-address"] form[role="search"]', "Address"]],
  ["Calendar", ['[data-alpha-suite-layer="calendar-search"] [role="search"]', "Search events"]],
  ["Clock", ['[data-alpha-suite-layer="clock-add-city"][data-state="open"]', "Search cities"]],
  ["Contacts", ['form[data-alpha-suite-layer="contacts-new"]', "First name"]],
  ["Notes", ['[data-alpha-suite-layer="notes-editor"]', "Title"]],
  ["Messages", ['[role="group"][aria-label="Recipients"]:not(:has(button))', "To"]],
  ["Inbox", ['form[role="search"][aria-label="Search Gmail"]', "Search mail"]],
  ["Maps", ['[data-alpha-suite-layer="maps-search"]', "Search Maps"]],
  ["Workflows", ['section[aria-label="Automation"] form', "Name"]],
  ["Slack", ['[data-alpha-slack-new-message][data-state="open"]', "Find a person"]],
  ["Telegram", ['[data-alpha-telegram-new-chat][data-state="open"]', "Username or phone number"]],
]);

function draftOf(id: string, view: string, prompt: string, expected: unknown): QaCase["draft"] {
  const target = view === "Clock" && id === "screen.fill-timer-minutes"
    ? ['[data-alpha-view="Clock"] [data-alpha-suite-layer="clock-timer-draft"]', "Minutes"] as const
    : drafts.get(view);
  if (!target || typeof expected !== "string" || (expected !== "" && !prompt.split(/\s+/u).includes(expected))) return undefined;
  const [form, label] = target;
  const scope = view === "Clock" || view === "Telegram" || view === "Slack" ? form : `[data-alpha-view="${view}"] ${form}`;
  return { label, expected, selector: `${scope} input[aria-label="${label}"]` };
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
      const unread = [
        ...misread(caseFields, read, ""), ...misread(expectFields, record(read.expect), "expect."),
        ...misread(deviceFields, record(read.device), "device."), ...misread(expectFields, record(record(read.device).expect), "device.expect."),
      ];
      if (unread.length > 0) problems.push(`${id}: the lever ignores ${unread.join("; ")}`);
      const after = text(read.after);
      const startView = text(read.startView) || "Home";
      const draft = draftOf(id, startView, prompt, read.draft);
      if (read.draft !== undefined && !draft) problems.push(`${id}: draft needs a supported start view and an empty string or one word from the prompt`);
      cases.push({
        id, area, prompt, startView, ...(draft ? { draft } : {}), ...(after === "" ? {} : { after }), fixture: text(read.fixture), setup: record(read.setup),
        ...(read.replySource === "phone" || read.replySource === "withheld" ? { replySource: read.replySource } : {}), outward: read.outward === true, expect: expectOf(read.expect), device: onDeviceOf(read.device),
      });
    }
  }
  for (const one of cases) if (one.after !== undefined && !seen.has(one.after)) problems.push(`${one.id}: follows ${one.after}, which no matrix file holds; it runs in a conversation of its own`);
  const said = new Set(conversations(cases, seen).flat().map((one) => one.id));
  for (const one of cases) if (!said.has(one.id)) problems.push(`${one.id}: its after chain loops back to it, so no run says it`);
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
    return trail.map((step, index) => {
      const prior = trail[index - 1];
      if (step.id === "screen.increase-timer-minutes" && step.startView === "Clock" && prior?.id === "screen.fill-timer-minutes"
        && prior.draft?.label === "Minutes" && prior.draft.expected === "7") {
        return { ...step, draft: { ...prior.draft, expected: "8" } };
      }
      return step.replySource === "phone" && !step.draft && step.startView === "Clock" && prior?.startView === step.startView && prior.draft
        ? { ...step, draft: prior.draft } : step;
    });
  };
  const wanted = new Set(cases.filter((one) => chosen.has(one.id)).flatMap((one) => path(one).map((step) => step.id)));
  const followed = new Set(cases.filter((one) => wanted.has(one.id) && one.after !== undefined).map((one) => one.after));
  return cases.filter((one) => wanted.has(one.id) && !followed.has(one.id)).map(path);
}

/** A skipped device prompt cannot require its setup turns. Keep it as a skipped root so its dependants also stay skipped. */
export function deviceConversations(cases: readonly QaCase[], chosen: ReadonlySet<string>): QaCase[][] {
  return conversations(cases.map((one) => {
    if (one.device.skip === undefined || one.after === undefined) return one;
    const { after: _after, ...skipped } = one;
    return skipped;
  }), chosen);
}
