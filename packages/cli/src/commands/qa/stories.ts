import { discoverStories, runQaCommand } from "vibestack/qa";
import { asRecord, parseJsonPayload, type CliContext, type CommandResult, type FlagSpecs, type FlagValues } from "../../runner.ts";

export const STORY_QA_SUBCOMMANDS = ["trace", "plan", "stories", "status", "record", "clean"] as const;
export type StoryQaSubcommand = (typeof STORY_QA_SUBCOMMANDS)[number];

export const storyQaFlags = {
  stories: { kind: "boolean", description: "run: execute cached story-driven QA from spec/**/*.md instead of the agent matrix" },
  changed: { kind: "boolean", description: "plan, stories, run: scope to stories affected by git changes or uncached fingerprints" },
  base: { kind: "string", description: "plan, stories, run: git base ref for --changed diff (for example origin/develop)" },
  story: { kind: "string", description: "trace, plan, stories, run, record: filter or target stories by id, slug, title, or spec substring" },
  all: { kind: "boolean", description: "plan, stories, run: include all stories regardless of git changes" },
  "no-cache": { kind: "boolean", description: "stories, run: bypass cached passing receipts or scripted-model results and re-run" },
  branch: { kind: "string", description: "trace, plan, stories, run, status, record: override git branch name for QA receipts" },
  summary: { kind: "boolean", description: "plan, stories, run, status: omit per-story metadata array from JSON output for compact summaries" },
  status: { kind: "string", description: "record: QA receipt verdict (pass or fail)" },
  evidence: { kind: "string", description: "record: path to exploratory or visual QA evidence directory" },
  note: { kind: "string", description: "record: short summary note stored on the QA receipt" },
} as const satisfies FlagSpecs;

export type StoryQaFlagValues = FlagValues<typeof storyQaFlags>;

export interface SpecStoryBucket {
  readonly total: number;
  readonly covered: number;
  readonly uncovered: number;
}

export interface SpecStoryCoverage {
  readonly total: number;
  readonly covered: number;
  readonly uncovered: number;
  readonly uncoveredStories: readonly string[];
  readonly bySpec: Readonly<Record<string, SpecStoryBucket>>;
}

export function isStoryQaSubcommand(value: string | undefined): value is StoryQaSubcommand {
  return STORY_QA_SUBCOMMANDS.some((known) => known === value);
}

export function hasStoryRunFlags(flags: StoryQaFlagValues): boolean {
  return (
    flags.stories
    || flags.changed
    || flags.all
    || flags.summary
    || flags.base !== undefined
    || flags.story !== undefined
    || flags.branch !== undefined
  );
}

function buildStoryQaArgs(
  sub: StoryQaSubcommand | "run",
  flags: StoryQaFlagValues,
  json: boolean,
): string[] {
  const targetSub = sub === "stories" ? "run" : sub;
  const args: string[] = [targetSub];

  if (targetSub === "plan" || targetSub === "run") {
    if (flags.changed) args.push("--changed");
    if (flags.all) args.push("--all");
    if (flags.base !== undefined) args.push("--base", flags.base);
    if (flags.story !== undefined) args.push("--story", flags.story);
    if (flags.branch !== undefined) args.push("--branch", flags.branch);
    if (flags.summary) args.push("--summary");
    if (targetSub === "run" && flags["no-cache"]) args.push("--no-cache");
  } else if (targetSub === "trace") {
    if (flags.story !== undefined) args.push("--story", flags.story);
    if (flags.branch !== undefined) args.push("--branch", flags.branch);
  } else if (targetSub === "status") {
    if (flags.branch !== undefined) args.push("--branch", flags.branch);
    if (flags.summary) args.push("--summary");
  } else if (targetSub === "record") {
    if (flags.story !== undefined) args.push("--story", flags.story);
    if (flags.status !== undefined) args.push("--status", flags.status);
    if (flags.evidence !== undefined) args.push("--evidence", flags.evidence);
    if (flags.note !== undefined) args.push("--note", flags.note);
    if (flags.branch !== undefined) args.push("--branch", flags.branch);
  }

  if (json) args.push("--json");
  return args;
}

function splitOutputLines(raw: string): string[] {
  const trimmed = raw.replace(/\r?\n$/u, "");
  return trimmed === "" ? [] : trimmed.split(/\r?\n/u);
}

function storyFailureMessage(
  sub: StoryQaSubcommand | "run",
  data: unknown,
  rawErr: string,
  rawOut: string,
): string {
  const obj = asRecord(data);
  if (typeof obj?.error === "string" && obj.error.length > 0) return obj.error;
  if (Array.isArray(obj?.problems) && typeof obj.problems[0] === "string") return obj.problems[0];
  if (Array.isArray(obj?.evidence) && obj.evidence.length > 0) {
    return `${String(obj.evidence.length)} story QA check(s) failed`;
  }
  const combined = [rawErr.trim(), rawOut.trim()].filter((part) => part.length > 0).join("\n");
  return combined.length > 0 ? combined : `qa ${sub} failed`;
}

export async function runStoryQa(
  sub: StoryQaSubcommand | "run",
  flags: StoryQaFlagValues,
  ctx: CliContext,
): Promise<CommandResult> {
  const args = buildStoryQaArgs(sub, flags, ctx.json);
  const outChunks: string[] = [];
  const errChunks: string[] = [];
  const exitCode = await runQaCommand(args, ctx.rootDir, {
    stdout: (text) => {
      outChunks.push(text);
    },
    stderr: (text) => {
      errChunks.push(text);
    },
  });

  const rawOut = outChunks.join("");
  const rawErr = errChunks.join("");

  if (ctx.json) {
    const data = parseJsonPayload(rawOut);
    if (exitCode === 0) {
      return { ok: true, data: data ?? { subcommand: sub, lines: splitOutputLines(rawOut) } };
    }
    return {
      ok: false,
      exitCode,
      message: storyFailureMessage(sub, data, rawErr, rawOut),
      ...(data !== undefined ? { data } : {}),
    };
  }

  const lines = splitOutputLines(rawOut);
  if (exitCode === 0) {
    return { ok: true, data: { subcommand: sub, lines }, lines };
  }
  return {
    ok: false,
    exitCode,
    message: storyFailureMessage(sub, undefined, rawErr, rawOut),
    data: { subcommand: sub, lines, errors: splitOutputLines(rawErr) },
  };
}

export function summarizeSpecStories(rootDir: string): SpecStoryCoverage {
  const stories = discoverStories(rootDir);
  const uncoveredStories: string[] = [];
  const bySpec = new Map<string, { total: number; covered: number; uncovered: number }>();
  let covered = 0;

  for (const story of stories) {
    const isCovered = story.coverage === "covered";
    if (isCovered) covered += 1;
    else uncoveredStories.push(story.id);
    const current = bySpec.get(story.spec) ?? { total: 0, covered: 0, uncovered: 0 };
    current.total += 1;
    if (isCovered) current.covered += 1;
    else current.uncovered += 1;
    bySpec.set(story.spec, current);
  }

  return {
    total: stories.length,
    covered,
    uncovered: stories.length - covered,
    uncoveredStories,
    bySpec: Object.fromEntries([...bySpec.entries()].sort(([a], [b]) => a.localeCompare(b))),
  };
}

export function specStoryCoverageLines(summary: SpecStoryCoverage): string[] {
  const out = [
    `spec stories: ${String(summary.total)} total, ${String(summary.covered)} covered by active journeys, ${String(summary.uncovered)} uncovered`,
  ];
  if (summary.uncoveredStories.length > 0) {
    const preview = summary.uncoveredStories.slice(0, 10);
    for (const id of preview) out.push(`  uncovered story: ${id}`);
    const remaining = summary.uncoveredStories.length - preview.length;
    if (remaining > 0) {
      out.push(`  ... and ${String(remaining)} more uncovered stories (run "pnpm cli qa status" for full breakdown)`);
    }
  }
  return out;
}
