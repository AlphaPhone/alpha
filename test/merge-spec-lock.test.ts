import { execFileSync, spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import {
  MERGE_DRIVER_COMMAND,
  MERGE_DRIVER_KEY,
  MERGE_DRIVER_NAME,
  emptyReviewLock,
  formatReviewLock,
  installMergeDriver,
  mergeReviewLocks,
  mergeSpecLockFiles,
  parseReviewLock,
  type ReviewLock,
} from "../scripts/merge-spec-lock.mjs";

const REPO_ROOT = path.resolve(import.meta.dirname, "..");
const SCRIPT_PATH = path.join(REPO_ROOT, "scripts/merge-spec-lock.mjs");

const createdDirs = new Set<string>();

const makeTempDir = (prefix: string): string => {
  const created = fs.mkdtempSync(path.join(os.tmpdir(), prefix));
  createdDirs.add(created);
  return created;
};

afterEach(() => {
  for (const created of [...createdDirs]) {
    createdDirs.delete(created);
    fs.rmSync(created, { recursive: true, force: true });
  }
});

function baseFixture(): ReviewLock {
  return {
    version: 1,
    specs: {
      "spec/kit/read.md": {
        "@document": ["111111111111"],
        "## Story: Read": ["222222222222"],
        "Story: Read / Rule A": ["aaaa11111111", "bbbb11111111"],
        "Story: Read / Rule B": ["aaaa22222222", "bbbb22222222"],
      },
      "spec/app/clock/index.md": {
        "@document": ["333333333333"],
        "## Story: Clock": ["444444444444"],
        "Story: Clock / Tick": ["cccc11111111", "dddd11111111"],
      },
    },
    contracts: {
      "apps/app/src/a.ts": "1111aaaa",
      "apps/app/src/b.ts": "2222bbbb",
    },
    unproved: {
      alpha_unit: {
        text: "text-a1",
        unproved: ["lemma_a1"],
      },
      beta_unit: {
        text: "text-b1",
        unproved: ["lemma_b1"],
      },
    },
  };
}

function expectCleanMerge(base: ReviewLock, ours: ReviewLock, theirs: ReviewLock): ReviewLock {
  const result = mergeReviewLocks(base, ours, theirs);
  expect(result.ok).toBe(true);
  if (!result.ok) throw new Error(`unexpected conflicts: ${JSON.stringify(result.conflicts)}`);
  return result.merged;
}

function runCli(args: string[], cwd = REPO_ROOT) {
  return spawnSync(process.execPath, [SCRIPT_PATH, ...args], {
    cwd,
    encoding: "utf8",
  });
}

function git(cwd: string, args: string[]) {
  return spawnSync("git", args, {
    cwd,
    encoding: "utf8",
    env: {
      ...process.env,
      GIT_AUTHOR_NAME: "Test",
      GIT_AUTHOR_EMAIL: "test@example.com",
      GIT_COMMITTER_NAME: "Test",
      GIT_COMMITTER_EMAIL: "test@example.com",
    },
  });
}

describe('merge-spec-lock (spec/kit/merge.md, "Story: Keep one copy of what both sides change")', () => {
  it("merges disjoint adds across specs, contracts, and unproved deterministically and commutatively", () => {
    const base = emptyReviewLock();
    const ours: ReviewLock = {
      version: 1,
      specs: {
        "spec/app/mail/index.md": {
          "@document": ["aaaa00000001"],
          "## Story: Mail": ["aaaa00000002"],
        },
        "spec/app/notes/index.md": {
          "@document": ["bbbb00000001"],
        },
      },
      contracts: {
        "apps/app/src/mail.ts": "deadbeef0001",
      },
      unproved: {
        mail_unit: { text: "mail-text", unproved: ["mail_ob"] },
      },
    };
    const theirs: ReviewLock = {
      version: 1,
      specs: {
        "spec/app/calendar/index.md": {
          "@document": ["cccc00000001"],
        },
        "spec/app/settings/index.md": {
          "@document": ["dddd00000001"],
        },
      },
      contracts: {
        "apps/app/src/calendar.ts": "deadbeef0002",
      },
      unproved: {
        calendar_unit: { text: "cal-text", unproved: ["cal_ob"] },
      },
    };

    const forward = expectCleanMerge(base, ours, theirs);
    const reverse = expectCleanMerge(base, theirs, ours);

    expect(formatReviewLock(forward)).toBe(formatReviewLock(reverse));
    expect(Object.keys(forward)).toEqual(["version", "specs", "contracts", "unproved"]);
    expect(Object.keys(forward.specs)).toEqual([
      "spec/app/calendar/index.md",
      "spec/app/mail/index.md",
      "spec/app/notes/index.md",
      "spec/app/settings/index.md",
    ]);
    expect(Object.keys(forward.contracts)).toEqual([
      "apps/app/src/calendar.ts",
      "apps/app/src/mail.ts",
    ]);
    expect(Object.keys(forward.unproved)).toEqual(["calendar_unit", "mail_unit"]);
  });

  it("merges disjoint updates across different specs, same-spec disjoint rules, contracts, and unproved", () => {
    const base = baseFixture();
    const ours: ReviewLock = structuredClone(base);
    const theirs: ReviewLock = structuredClone(base);

    ours.specs["spec/kit/read.md"]["Story: Read / Rule A"] = ["aaaa99999999", "bbbb99999999"];
    ours.contracts["apps/app/src/a.ts"] = "9999aaaa";
    ours.unproved.alpha_unit = { text: "text-a2", unproved: ["lemma_a2"] };

    theirs.specs["spec/kit/read.md"]["Story: Read / Rule B"] = ["aaaa88888888", "bbbb88888888", "cccc88888888"];
    theirs.specs["spec/app/clock/index.md"]["Story: Clock / Tick"] = ["cccc77777777", "dddd77777777"];
    theirs.contracts["apps/app/src/b.ts"] = "8888bbbb";
    theirs.unproved.beta_unit = { text: "text-b2", unproved: ["lemma_b1", "lemma_b2"] };

    const merged = expectCleanMerge(base, ours, theirs);

    expect(merged.specs["spec/kit/read.md"]["Story: Read / Rule A"]).toEqual(["aaaa99999999", "bbbb99999999"]);
    expect(merged.specs["spec/kit/read.md"]["Story: Read / Rule B"]).toEqual([
      "aaaa88888888",
      "bbbb88888888",
      "cccc88888888",
    ]);
    expect(merged.specs["spec/app/clock/index.md"]["Story: Clock / Tick"]).toEqual([
      "cccc77777777",
      "dddd77777777",
    ]);
    expect(merged.contracts).toEqual({
      "apps/app/src/a.ts": "9999aaaa",
      "apps/app/src/b.ts": "8888bbbb",
    });
    expect(merged.unproved).toEqual({
      alpha_unit: { text: "text-a2", unproved: ["lemma_a2"] },
      beta_unit: { text: "text-b2", unproved: ["lemma_b1", "lemma_b2"] },
    });
  });

  it("merges clean deletes and convergent identical edits", () => {
    const base = baseFixture();
    const ours: ReviewLock = structuredClone(base);
    const theirs: ReviewLock = structuredClone(base);

    delete ours.specs["spec/app/clock/index.md"];
    delete ours.specs["spec/kit/read.md"]["Story: Read / Rule A"];
    delete theirs.contracts["apps/app/src/b.ts"];
    delete ours.unproved.beta_unit;
    delete theirs.unproved.beta_unit;

    ours.contracts["apps/app/src/a.ts"] = "same-digest";
    theirs.contracts["apps/app/src/a.ts"] = "same-digest";

    const merged = expectCleanMerge(base, ours, theirs);

    expect(Object.keys(merged.specs)).toEqual(["spec/kit/read.md"]);
    expect(Object.keys(merged.specs["spec/kit/read.md"])).toEqual([
      "@document",
      "## Story: Read",
      "Story: Read / Rule B",
    ]);
    expect(merged.contracts).toEqual({ "apps/app/src/a.ts": "same-digest" });
    expect(merged.unproved).toEqual({
      alpha_unit: { text: "text-a1", unproved: ["lemma_a1"] },
    });
  });

  it("preserves Vibestack topological spec ordering, pins @document first, and canonicalizes unproved keys", () => {
    const base: ReviewLock = {
      version: 1,
      specs: {
        "spec/z/dep.md": {
          "@document": ["111111111111"],
          "Story: Dep / First": ["a1", "b1"],
        },
        "spec/a/root.md": {
          "@document": ["222222222222"],
          "Story: Root / First": ["c1", "d1"],
        },
      },
      contracts: {},
      unproved: {},
    };
    const ours: ReviewLock = {
      version: 1,
      specs: {
        "spec/z/dep.md": {
          "Story: Dep / First": ["a1", "b1"],
          "@document": ["111111111111"],
          "Story: Dep / Ours": ["a2", "b2"],
        },
        "spec/m/mid.md": {
          "@document": ["333333333333"],
        },
        "spec/a/root.md": {
          "@document": ["222222222222"],
          "Story: Root / First": ["c1", "d1"],
        },
      },
      contracts: {},
      unproved: {
        unit_one: { unproved: ["ob1"], text: "t1" },
      },
    };
    const theirs: ReviewLock = {
      version: 1,
      specs: {
        "spec/z/dep.md": {
          "@document": ["111111111111"],
          "Story: Dep / First": ["a1", "b1"],
          "Story: Dep / Theirs": ["a3", "b3"],
        },
        "spec/a/root.md": {
          "@document": ["222222222222"],
          "Story: Root / First": ["c1", "d1"],
        },
        "spec/b/tail.md": {
          "@document": ["444444444444"],
        },
      },
      contracts: {},
      unproved: {},
    };

    const merged = expectCleanMerge(base, ours, theirs);

    expect(Object.keys(merged.specs)).toEqual([
      "spec/z/dep.md",
      "spec/m/mid.md",
      "spec/a/root.md",
      "spec/b/tail.md",
    ]);
    expect(Object.keys(merged.specs["spec/z/dep.md"])).toEqual([
      "@document",
      "Story: Dep / First",
      "Story: Dep / Ours",
      "Story: Dep / Theirs",
    ]);
    expect(Object.keys(merged.unproved.unit_one)).toEqual(["text", "unproved"]);
    const formatted = formatReviewLock(merged);
    expect(formatted.endsWith("\n")).toBe(true);
    expect(formatted.endsWith("\n\n")).toBe(false);
    expect(formatted).toContain('  "version": 1,\n  "specs": {\n');
  });

  it("reports true same-key and modify/delete conflicts across specs, rules, contracts, and unproved", () => {
    const base = baseFixture();

    const sameRuleOurs = structuredClone(base);
    const sameRuleTheirs = structuredClone(base);
    sameRuleOurs.specs["spec/kit/read.md"]["Story: Read / Rule A"] = ["1111", "2222"];
    sameRuleTheirs.specs["spec/kit/read.md"]["Story: Read / Rule A"] = ["1111", "3333"];
    const sameRuleRes = mergeReviewLocks(base, sameRuleOurs, sameRuleTheirs);
    expect(sameRuleRes.ok).toBe(false);
    if (!sameRuleRes.ok) {
      expect(sameRuleRes.conflicts).toHaveLength(1);
      expect(sameRuleRes.conflicts[0].path).toContain("spec/kit/read.md");
      expect(sameRuleRes.conflicts[0].path).toContain("Story: Read / Rule A");
    }

    const addAddOurs = structuredClone(base);
    const addAddTheirs = structuredClone(base);
    addAddOurs.specs["spec/app/new.md"] = { "@document": ["aaa"] };
    addAddTheirs.specs["spec/app/new.md"] = { "@document": ["bbb"] };
    expect(mergeReviewLocks(base, addAddOurs, addAddTheirs).ok).toBe(false);

    const modDelOurs = structuredClone(base);
    const modDelTheirs = structuredClone(base);
    delete modDelOurs.specs["spec/app/clock/index.md"];
    modDelTheirs.specs["spec/app/clock/index.md"]["@document"] = ["999999999999"];
    expect(mergeReviewLocks(base, modDelOurs, modDelTheirs).ok).toBe(false);

    const contractOurs = structuredClone(base);
    const contractTheirs = structuredClone(base);
    contractOurs.contracts["apps/app/src/a.ts"] = "aaa1";
    contractTheirs.contracts["apps/app/src/a.ts"] = "aaa2";
    expect(mergeReviewLocks(base, contractOurs, contractTheirs).ok).toBe(false);

    const unprovedOurs = structuredClone(base);
    const unprovedTheirs = structuredClone(base);
    unprovedOurs.unproved.alpha_unit = { text: "t-ours", unproved: ["lemma_a1"] };
    unprovedTheirs.unproved.alpha_unit = { text: "t-theirs", unproved: ["lemma_a1"] };
    expect(mergeReviewLocks(base, unprovedOurs, unprovedTheirs).ok).toBe(false);
  });

  it("rejects malformed inputs and leaves ours untouched on error or conflict", () => {
    expect(parseReviewLock("{not json", "bad").ok).toBe(false);
    expect(parseReviewLock("[]", "bad").ok).toBe(false);
    expect(parseReviewLock(JSON.stringify({ version: 2, specs: {}, contracts: {}, unproved: {} })).ok).toBe(false);
    expect(parseReviewLock(JSON.stringify({ version: 1, specs: {}, contracts: {}, unproved: {}, extra: true })).ok).toBe(false);
    expect(parseReviewLock(JSON.stringify({ version: 1, specs: { "not-md": {} }, contracts: {}, unproved: {} })).ok).toBe(false);
    expect(parseReviewLock(JSON.stringify({ version: 1, specs: { "spec/a.md": { r: "not-array" } }, contracts: {}, unproved: {} })).ok).toBe(false);
    expect(parseReviewLock(JSON.stringify({ version: 1, specs: {}, contracts: { "src/a.ts": 123 }, unproved: {} })).ok).toBe(false);
    expect(parseReviewLock(JSON.stringify({ version: 1, specs: {}, contracts: {}, unproved: { u: { text: "x", unproved: [1] } } })).ok).toBe(false);
    expect(parseReviewLock(JSON.stringify({ version: 1, specs: {}, contracts: {}, unproved: { u: { text: "x", unproved: [], extra: 1 } } })).ok).toBe(false);
    expect(parseReviewLock("", "empty-base", { allowEmpty: true }).ok).toBe(true);
    expect(parseReviewLock("", "empty-ours", { allowEmpty: false }).ok).toBe(false);

    const dir = makeTempDir("merge-spec-lock-malformed-");
    const baseFile = path.join(dir, "base.json");
    const oursFile = path.join(dir, "ours.json");
    const theirsFile = path.join(dir, "theirs.json");
    const originalOurs = formatReviewLock(baseFixture());
    fs.writeFileSync(baseFile, "{broken json", "utf8");
    fs.writeFileSync(oursFile, originalOurs, "utf8");
    fs.writeFileSync(theirsFile, originalOurs, "utf8");

    const cli = runCli([baseFile, oursFile, theirsFile, "spec/lock.json"]);
    expect(cli.status).toBe(1);
    expect(cli.stderr).toContain("invalid JSON");
    expect(fs.readFileSync(oursFile, "utf8")).toBe(originalOurs);

    const badArgs = runCli([]);
    expect(badArgs.status).toBe(1);
  });

  it("handles empty ancestor file in add/add scenarios via mergeSpecLockFiles", () => {
    const dir = makeTempDir("merge-spec-lock-empty-base-");
    const baseFile = path.join(dir, "base.json");
    const oursFile = path.join(dir, "ours.json");
    const theirsFile = path.join(dir, "theirs.json");
    fs.writeFileSync(baseFile, "", "utf8");
    fs.writeFileSync(
      oursFile,
      formatReviewLock({
        version: 1,
        specs: { "spec/app/a.md": { "@document": ["aaa"] } },
        contracts: {},
        unproved: {},
      }),
      "utf8",
    );
    fs.writeFileSync(
      theirsFile,
      formatReviewLock({
        version: 1,
        specs: { "spec/app/b.md": { "@document": ["bbb"] } },
        contracts: {},
        unproved: {},
      }),
      "utf8",
    );

    const res = mergeSpecLockFiles(baseFile, oursFile, theirsFile);
    expect(res.ok).toBe(true);
    const written = JSON.parse(fs.readFileSync(oursFile, "utf8")) as ReviewLock;
    expect(Object.keys(written.specs)).toEqual(["spec/app/a.md", "spec/app/b.md"]);
  });

  it("round-trips the repository spec/lock.json byte-for-byte and merges disjoint real-spec edits cleanly", () => {
    const realRaw = fs.readFileSync(path.join(REPO_ROOT, "spec/lock.json"), "utf8");
    const parsed = parseReviewLock(realRaw, "spec/lock.json");
    expect(parsed.ok).toBe(true);
    if (!parsed.ok) return;

    const identity = expectCleanMerge(parsed.value, parsed.value, parsed.value);
    expect(formatReviewLock(identity)).toBe(realRaw);

    const specKeys = Object.keys(parsed.value.specs);
    expect(specKeys.length).toBeGreaterThan(2);
    const firstKey = specKeys[0];
    const lastKey = specKeys[specKeys.length - 1];

    const ours = structuredClone(parsed.value);
    const theirs = structuredClone(parsed.value);
    ours.specs[firstKey]["@document"] = ["000000000001"];
    theirs.specs[lastKey]["@document"] = ["000000000002"];

    const merged = expectCleanMerge(parsed.value, ours, theirs);
    expect(Object.keys(merged.specs)).toEqual(specKeys);
    expect(merged.specs[firstKey]["@document"]).toEqual(["000000000001"]);
    expect(merged.specs[lastKey]["@document"]).toEqual(["000000000002"]);
  });

  it("integrates with real git merge via .gitattributes and --install", () => {
    const nonGitDir = makeTempDir("merge-spec-lock-nongit-");
    expect(installMergeDriver(nonGitDir)).toEqual({
      ok: true,
      changed: false,
      skipped: "not-a-git-repo",
    });

    const repo = makeTempDir("merge-spec-lock-git-");
    expect(git(repo, ["init", "-q", "-b", "main"]).status).toBe(0);
    fs.mkdirSync(path.join(repo, "scripts"), { recursive: true });
    fs.mkdirSync(path.join(repo, "spec"), { recursive: true });
    fs.copyFileSync(SCRIPT_PATH, path.join(repo, "scripts/merge-spec-lock.mjs"));
    fs.writeFileSync(path.join(repo, ".gitattributes"), "spec/lock.json merge=spec-lock\n", "utf8");
    const base = baseFixture();
    fs.writeFileSync(path.join(repo, "spec/lock.json"), formatReviewLock(base), "utf8");
    expect(git(repo, ["add", "-A"]).status).toBe(0);
    expect(git(repo, ["commit", "-q", "-m", "base"]).status).toBe(0);

    expect(installMergeDriver(repo)).toEqual({ ok: true, changed: true });
    expect(installMergeDriver(repo)).toEqual({ ok: true, changed: false });
    expect(execFileSync("git", ["config", "--local", "--get", `${MERGE_DRIVER_KEY}.name`], { cwd: repo, encoding: "utf8" }).trim()).toBe(MERGE_DRIVER_NAME);
    expect(execFileSync("git", ["config", "--local", "--get", `${MERGE_DRIVER_KEY}.driver`], { cwd: repo, encoding: "utf8" }).trim()).toBe(MERGE_DRIVER_COMMAND);

    expect(git(repo, ["checkout", "-q", "-b", "branch-a"]).status).toBe(0);
    const branchA = structuredClone(base);
    branchA.specs["spec/app/alpha/index.md"] = { "@document": ["aaaa1111aaaa"] };
    branchA.specs["spec/kit/read.md"]["Story: Read / Rule A"] = ["new-a-1", "new-a-2"];
    fs.writeFileSync(path.join(repo, "spec/lock.json"), formatReviewLock(branchA), "utf8");
    expect(git(repo, ["commit", "-q", "-am", "branch a"]).status).toBe(0);

    expect(git(repo, ["checkout", "-q", "-b", "branch-b", "main"]).status).toBe(0);
    const branchB = structuredClone(base);
    branchB.specs["spec/app/beta/index.md"] = { "@document": ["bbbb2222bbbb"] };
    branchB.specs["spec/kit/read.md"]["Story: Read / Rule B"] = ["new-b-1", "new-b-2"];
    fs.writeFileSync(path.join(repo, "spec/lock.json"), formatReviewLock(branchB), "utf8");
    expect(git(repo, ["commit", "-q", "-am", "branch b"]).status).toBe(0);

    const cleanMerge = git(repo, ["merge", "--no-edit", "branch-a"]);
    expect(cleanMerge.status, cleanMerge.stderr).toBe(0);
    const mergedText = fs.readFileSync(path.join(repo, "spec/lock.json"), "utf8");
    const mergedParsed = parseReviewLock(mergedText);
    expect(mergedParsed.ok).toBe(true);
    if (!mergedParsed.ok) return;
    expect(mergedParsed.value.specs["spec/app/alpha/index.md"]).toEqual({ "@document": ["aaaa1111aaaa"] });
    expect(mergedParsed.value.specs["spec/app/beta/index.md"]).toEqual({ "@document": ["bbbb2222bbbb"] });
    expect(mergedParsed.value.specs["spec/kit/read.md"]["Story: Read / Rule A"]).toEqual(["new-a-1", "new-a-2"]);
    expect(mergedParsed.value.specs["spec/kit/read.md"]["Story: Read / Rule B"]).toEqual(["new-b-1", "new-b-2"]);

    expect(git(repo, ["checkout", "-q", "-b", "conflict-a", "main"]).status).toBe(0);
    const conflictA = structuredClone(base);
    conflictA.specs["spec/kit/read.md"]["Story: Read / Rule A"] = ["conflict-1", "conflict-a"];
    fs.writeFileSync(path.join(repo, "spec/lock.json"), formatReviewLock(conflictA), "utf8");
    expect(git(repo, ["commit", "-q", "-am", "conflict a"]).status).toBe(0);

    expect(git(repo, ["checkout", "-q", "-b", "conflict-b", "main"]).status).toBe(0);
    const conflictB = structuredClone(base);
    conflictB.specs["spec/kit/read.md"]["Story: Read / Rule A"] = ["conflict-1", "conflict-b"];
    fs.writeFileSync(path.join(repo, "spec/lock.json"), formatReviewLock(conflictB), "utf8");
    expect(git(repo, ["commit", "-q", "-am", "conflict b"]).status).toBe(0);

    const failedMerge = git(repo, ["merge", "--no-edit", "conflict-a"]);
    expect(failedMerge.status).not.toBe(0);
    expect(failedMerge.stderr).toContain("Story: Read / Rule A");
    const statusOut = git(repo, ["status", "--short"]).stdout;
    expect(statusOut).toContain("UU spec/lock.json");
    expect(parseReviewLock(fs.readFileSync(path.join(repo, "spec/lock.json"), "utf8")).ok).toBe(true);
  });
});
