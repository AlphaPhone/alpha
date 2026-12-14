import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { list, record, text, texts } from "./device-data.ts";
import { unjudged } from "./evaluate.ts";
import { type QaCase, loadMatrix } from "./matrix.ts";
import { type SpecStoryCoverage, specStoryCoverageLines, summarizeSpecStories } from "./stories.ts";

/** One line of the owner's QA list: what they say, or, for a line that is no prompt, the beginnings of the case ids that stand for it. */
export interface QaLine {
  readonly section: string;
  readonly line: string;
  readonly cases?: readonly string[];
}

/** A case's latest result in one place it runs: its status, when its report was written, and the report. */
export interface Seen {
  readonly status: string;
  readonly at: number;
  readonly report: string;
  /** For a pass, the checks of the state the case asks for that the lever left to a person: a pass with any proves what was said and done, not what the phone holds. */
  readonly unjudged?: readonly string[];
  /** How many fixture requirements the lever left unverified. */
  readonly unmet?: number;
  /** Device runs: the Alpha version it ran on. */
  readonly alphaVersion?: string;
}

export interface CaseCoverage {
  readonly id: string;
  readonly local?: Seen;
  readonly device?: Seen;
}

export interface LineCoverage {
  readonly section: string;
  readonly line: string;
  readonly cases: readonly CaseCoverage[];
  /**
   * How far its cases prove the line: `device` when every case passed on the phone and `local` when every case passed
   * on this machine, each with the state judged; `unjudged` when every case passed somewhere but some only with the
   * state left to a person, which proves no line; `open` otherwise.
   */
  readonly covered: "device" | "local" | "unjudged" | "open";
}

/** Every line of the owner's QA list with the matrix cases that serve it and their latest local and device results. */
export interface Coverage {
  readonly lines: readonly LineCoverage[];
  /** Lines no matrix case serves. */
  readonly uncovered: readonly string[];
  /** Cases that serve no line of the list. */
  readonly unlisted: readonly string[];
  readonly problems: readonly string[];
  readonly reports: { readonly local: number; readonly device: number };
  readonly specStories?: SpecStoryCoverage;
}

const plain = (words: string) => words.toLowerCase().replace(/[‘’']/gu, "").replace(/[^a-z0-9]+/gu, " ").trim();

/** The QA list `file` holds: the JSON list of the lever, or the owner's Markdown (`## Section`, then `- line`), whose non-prompt lines take their case ids from `known`. */
export function readQaList(file: string, known: readonly QaLine[]): QaLine[] {
  const source = fs.readFileSync(file, "utf8");
  if (file.endsWith(".json")) {
    return list(JSON.parse(source)).map(record).map((one) => ({ section: text(one.section), line: text(one.line), ...(Array.isArray(one.cases) ? { cases: texts(one.cases) } : {}) }))
      .filter((one) => one.line !== "");
  }
  const byLine = new Map(known.map((one) => [one.line, one.cases]));
  let section = "";
  return source.split("\n").flatMap((row) => {
    if (row.startsWith("## ")) section = row.slice(3).trim();
    if (!row.startsWith("- ") || section === "") return [];
    const line = row.slice(2).trim();
    const cases = byLine.get(line);
    return [{ section, line, ...(cases === undefined ? {} : { cases }) }];
  });
}

/** Whether `one` serves `line`: its prompt is one of the line's prompts (alternatives split by " / "), or its id begins as the line names. */
export function serves(line: QaLine, one: QaCase): boolean {
  if (line.cases !== undefined) return line.cases.some((start) => one.id.startsWith(start));
  return line.line.split(" / ").map(plain).includes(plain(one.prompt));
}

function isSamePath(left: string, right: string): boolean {
  const resolvedLeft = path.resolve(left);
  const resolvedRight = path.resolve(right);
  if (resolvedLeft === resolvedRight) return true;
  try {
    return fs.realpathSync(resolvedLeft) === fs.realpathSync(resolvedRight);
  } catch {
    return false;
  }
}

const reportFiles = (directory: string, prefix?: string) => (
  fs.existsSync(directory)
    ? fs
        .readdirSync(directory)
        .filter((name) => prefix === undefined || name.startsWith(prefix))
        .map((name) => path.join(directory, name, "report.json"))
        .filter((file) => fs.existsSync(file))
    : []
);

/** The report files of the local lever's runs, of every worktree's state under `~/.cache/alpha/qa`. */
export function localReports(): string[] {
  const states = path.join(os.homedir(), ".cache/alpha/qa");
  return fs.existsSync(states) ? fs.readdirSync(states).flatMap((state) => reportFiles(path.join(states, state, "runs"))) : [];
}

/** The report files of `qa device` in each of `places`: a directory that holds one, or the directories just under it that do. */
export function deviceReports(places: readonly string[]): string[] {
  const tmpRoot = os.tmpdir();
  return places
    .flatMap((place) => {
      const direct = path.join(place, "report.json");
      if (fs.existsSync(direct)) return [direct];
      const prefix = isSamePath(place, tmpRoot) ? "alpha-qa-device-" : undefined;
      return reportFiles(place, prefix);
    })
    .filter((file) => {
      try {
        return typeof record(JSON.parse(fs.readFileSync(file, "utf8"))).serial === "string";
      } catch {
        return false;
      }
    });
}

/** The latest result of each case over `files`, the newest report winning; a report that cannot be read is a problem. */
function latest(files: readonly string[], device: boolean, problems: string[]): Map<string, Seen> {
  const found = new Map<string, Seen>();
  const dated = files.map((file) => ({ file, at: fs.statSync(file).mtimeMs })).sort((one, other) => one.at - other.at);
  for (const { file, at } of dated) {
    let report: Readonly<Record<string, unknown>>;
    try {
      report = record(JSON.parse(fs.readFileSync(file, "utf8")));
    } catch (cause) {
      problems.push(`${file}: not JSON (${cause instanceof Error ? cause.message : String(cause)})`);
      continue;
    }
    for (const result of list(report.results).map(record)) {
      const id = text(result.id);
      if (id === "") continue;
      const unmet = list(record(result.observed).unmet).length;
      const version = text(result.alphaVersion) || text(report.alphaVersion);
      const status = text(result.status);
      const left = status === "pass" ? unjudged(list(result.checks).map(record).map((check) => ({ name: text(check.name), verdict: text(check.verdict) }))) : [];
      found.set(id, { status, at, report: file, ...(left.length === 0 ? {} : { unjudged: left }), ...(device && version !== "" ? { alphaVersion: version } : {}), ...(!device || unmet > 0 ? { unmet } : {}) });
    }
  }
  return found;
}

const setupPass = (seen: Seen | undefined) => seen?.status === "pass" && !seen.unmet;

/** Whether `seen` is a pass that judged everything its case asks for, the state included. */
export const judgedPass = (seen: Seen | undefined) => setupPass(seen) && seen?.unjudged === undefined;

function coveredBy(cases: readonly CaseCoverage[]): LineCoverage["covered"] {
  if (cases.length === 0) return "open";
  if (cases.every((one) => judgedPass(one.device))) return "device";
  if (cases.every((one) => judgedPass(one.local))) return "local";
  if (!cases.every((one) => setupPass(one.local) || setupPass(one.device))) return "open";
  return cases.some((one) => !judgedPass(one.local) && !judgedPass(one.device)) ? "unjudged" : "open";
}

/** Map each line of `qaList` to the cases of the matrix in `matrixDir` that serve it, with each case's latest result in `local` and `device` reports. */
export function coverage(qaList: readonly QaLine[], matrixDir: string, local: readonly string[], device: readonly string[], rootDir?: string): Coverage {
  const matrix = loadMatrix(matrixDir);
  const problems = [...matrix.problems];
  const ranLocally = latest(local, false, problems);
  const ranOnDevice = latest(device, true, problems);
  const seen = (id: string): CaseCoverage => {
    const here = ranLocally.get(id);
    const there = ranOnDevice.get(id);
    return { id, ...(here === undefined ? {} : { local: here }), ...(there === undefined ? {} : { device: there }) };
  };
  const lines = qaList.map((line) => {
    const cases = matrix.cases.filter((one) => serves(line, one)).map((one) => seen(one.id));
    return { section: line.section, line: line.line, cases, covered: coveredBy(cases) };
  });
  const specStories = rootDir === undefined ? undefined : summarizeSpecStories(rootDir);
  return {
    lines,
    uncovered: lines.filter((line) => line.cases.length === 0).map((line) => `${line.section}: ${line.line}`),
    unlisted: matrix.cases.filter((one) => !qaList.some((line) => serves(line, one))).map((one) => one.id),
    problems,
    reports: { local: local.length, device: device.length },
    ...(specStories === undefined ? {} : { specStories }),
  };
}

const when = (at: number) => {
  const day = new Date(at);
  const two = (value: number) => String(value).padStart(2, "0");
  return `${two(day.getMonth() + 1)}-${two(day.getDate())} ${two(day.getHours())}:${two(day.getMinutes())}`;
};

const said = (where: string, seen: Seen | undefined) => (seen === undefined
  ? `${where} never`
  : `${where} ${seen.status}${seen.unjudged === undefined ? "" : " (state unjudged)"}${seen.unmet ? ` (${String(seen.unmet)} setup unmet)` : ""} ${when(seen.at)}${seen.alphaVersion === undefined ? "" : ` Alpha ${seen.alphaVersion}`}`);

/** `found` for a person: each section, its lines marked as covered (✓ device, ~ local, ◦ only with some state unjudged, • open) with how many of their cases passed, and each case's latest local and device result. */
export function coverageLines(found: Coverage): string[] {
  const width = Math.max(0, ...found.lines.flatMap((line) => line.cases.map((one) => one.id.length)));
  const marks = { device: "✓", local: "~", unjudged: "◦", open: "•" } as const;
  const passed = (cases: readonly CaseCoverage[], where: "local" | "device") => {
    const open = cases.filter((one) => setupPass(one[where]) && !judgedPass(one[where])).length;
    const unmet = cases.filter((one) => one[where]?.status === "pass" && one[where]?.unmet).length;
    return `${String(cases.filter((one) => judgedPass(one[where])).length)}/${String(cases.length)}${open === 0 ? "" : ` +${String(open)} state unjudged`}${unmet === 0 ? "" : ` +${String(unmet)} setup unmet`}`;
  };
  const out: string[] = [];
  let section = "";
  for (const line of found.lines) {
    if (line.section !== section) {
      out.push(`${section === "" ? "" : "\n"}## ${line.section}`);
      section = line.section;
    }
    out.push(line.cases.length === 0 ? `✗ ${line.line}  (no matrix case)` : `${marks[line.covered]} ${line.line}  (local ${passed(line.cases, "local")}, device ${passed(line.cases, "device")})`);
    for (const one of line.cases) out.push(`    ${one.id.padEnd(width)}  ${said("local", one.local)} · ${said("device", one.device)}`);
  }
  const all = [...new Map(found.lines.flatMap((line) => line.cases.map((one) => [one.id, one] as const))).values()];
  const lines = found.lines.filter((line) => line.cases.length > 0);
  const every = (where: "local" | "device") => lines.filter((line) => line.cases.every((one) => judgedPass(one[where]))).length;
  out.push(
    "",
    `${String(found.lines.length)} lines: ${String(every("local"))} pass every case locally, ${String(every("device"))} on the device, each with the state judged; ${String(lines.filter((line) => line.covered === "unjudged").length)} pass only with some state left to a person; ${String(found.uncovered.length)} have no case`,
    `${String(all.length)} cases: ${String(all.filter((one) => one.local === undefined).length)} never run locally, ${String(all.filter((one) => one.device === undefined).length)} never on the device; ${String(all.filter((one) => one.local?.unjudged !== undefined).length)} local and ${String(all.filter((one) => one.device?.unjudged !== undefined).length)} device passes left the state unjudged; from ${String(found.reports.local)} local and ${String(found.reports.device)} device reports`,
    ...(found.unlisted.length === 0 ? [] : [`cases serving no line: ${found.unlisted.join(", ")}`]),
    ...(found.specStories === undefined || found.specStories.total === 0 ? [] : specStoryCoverageLines(found.specStories)),
    ...found.problems.map((problem) => `problem: ${problem}`),
  );
  return out;
}
