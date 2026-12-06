#!/usr/bin/env node
import { execFileSync, spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import process from "node:process";
import { fileURLToPath } from "node:url";

export const MERGE_DRIVER_KEY = "merge.spec-lock";
export const MERGE_DRIVER_NAME = "Deterministic 3-way merge driver for spec/lock.json";
export const MERGE_DRIVER_COMMAND = "node scripts/merge-spec-lock.mjs %O %A %B %P";

const TOP_LEVEL_KEYS = new Set(["version", "specs", "contracts", "unproved"]);
const ACCEPTED_KEYS = new Set(["text", "unproved"]);
const DOCUMENT_KEY = "@document";
const START_ANCHOR = Symbol("start");

const isPlainObject = (value) =>
  value !== null && typeof value === "object" && !Array.isArray(value);

const isStringArray = (value) =>
  Array.isArray(value) && value.every((item) => typeof item === "string");

const isValidSpecKey = (key) =>
  typeof key === "string" && key.includes("/") && key.endsWith(".md") && !key.endsWith("/.md") && key.length > 4;

const compareCodeUnit = (a, b) => (a < b ? -1 : a > b ? 1 : 0);

const setOwn = (target, key, value) => {
  Object.defineProperty(target, key, {
    value,
    enumerable: true,
    writable: true,
    configurable: true,
  });
};

const sameStringArray = (a, b) =>
  a.length === b.length && a.every((item, index) => item === b[index]);

const sameAccepted = (a, b) =>
  a.text === b.text && sameStringArray(a.unproved, b.unproved);

const sameSpecLock = (a, b) => {
  const keysA = Object.keys(a);
  const keysB = Object.keys(b);
  if (!sameStringArray(keysA, keysB)) return false;
  return keysA.every((key) => sameStringArray(a[key], b[key]));
};

const cloneAccepted = (entry) => ({
  text: entry.text,
  unproved: [...entry.unproved],
});

const cloneSpecLock = (specLock) => {
  const out = {};
  const keys = Object.keys(specLock);
  if (Object.hasOwn(specLock, DOCUMENT_KEY)) {
    setOwn(out, DOCUMENT_KEY, [...specLock[DOCUMENT_KEY]]);
  }
  for (const key of keys) {
    if (key === DOCUMENT_KEY) continue;
    setOwn(out, key, [...specLock[key]]);
  }
  return out;
};

export const emptyReviewLock = () => ({
  version: 1,
  specs: {},
  contracts: {},
  unproved: {},
});

export function parseReviewLock(raw, label = "spec/lock.json", options = {}) {
  const { allowEmpty = false } = options;
  if (typeof raw !== "string") {
    return { ok: false, error: `${label}: expected UTF-8 string content` };
  }
  if (allowEmpty && raw.trim() === "") {
    return { ok: true, value: emptyReviewLock() };
  }
  let parsed;
  try {
    parsed = JSON.parse(raw);
  } catch (error) {
    const detail = error instanceof Error ? error.message : String(error);
    return { ok: false, error: `${label}: invalid JSON (${detail})` };
  }
  if (!isPlainObject(parsed)) {
    return { ok: false, error: `${label}: root value must be a JSON object` };
  }
  for (const key of Object.keys(parsed)) {
    if (!TOP_LEVEL_KEYS.has(key)) {
      return { ok: false, error: `${label}: unsupported top-level key "${key}"` };
    }
  }
  if (parsed.version !== 1) {
    return { ok: false, error: `${label}: unsupported lock version ${JSON.stringify(parsed.version)}` };
  }
  if (!isPlainObject(parsed.specs) || !isPlainObject(parsed.contracts) || !isPlainObject(parsed.unproved)) {
    return { ok: false, error: `${label}: specs, contracts, and unproved must be objects` };
  }
  for (const [specFile, rules] of Object.entries(parsed.specs)) {
    if (!isValidSpecKey(specFile)) {
      return { ok: false, error: `${label}: invalid spec key "${specFile}"` };
    }
    if (!isPlainObject(rules)) {
      return { ok: false, error: `${label}: specs["${specFile}"] must be an object` };
    }
    for (const [ruleKey, hashes] of Object.entries(rules)) {
      if (!isStringArray(hashes)) {
        return { ok: false, error: `${label}: specs["${specFile}"]["${ruleKey}"] must be an array of strings` };
      }
    }
  }
  for (const [contractFile, digest] of Object.entries(parsed.contracts)) {
    if (typeof digest !== "string") {
      return { ok: false, error: `${label}: contracts["${contractFile}"] must be a string` };
    }
  }
  for (const [unit, entry] of Object.entries(parsed.unproved)) {
    if (!isPlainObject(entry)) {
      return { ok: false, error: `${label}: unproved["${unit}"] must be an object` };
    }
    for (const key of Object.keys(entry)) {
      if (!ACCEPTED_KEYS.has(key)) {
        return { ok: false, error: `${label}: unproved["${unit}"] has unsupported key "${key}"` };
      }
    }
    if (typeof entry.text !== "string" || !isStringArray(entry.unproved)) {
      return { ok: false, error: `${label}: unproved["${unit}"] must have string "text" and string[] "unproved"` };
    }
  }
  return { ok: true, value: parsed };
}

export function formatReviewLock(lock) {
  return JSON.stringify(
    {
      version: 1,
      specs: lock.specs,
      contracts: lock.contracts,
      unproved: lock.unproved,
    },
    null,
    2,
  ) + "\n";
}

function collectAnchoredRuns(keys, baseSet, includeKey) {
  const runs = new Map();
  let anchor = START_ANCHOR;
  for (const key of keys) {
    if (baseSet.has(key)) {
      anchor = key;
    } else if (includeKey(key)) {
      const bucket = runs.get(anchor);
      if (bucket) bucket.push(key);
      else runs.set(anchor, [key]);
    }
  }
  return runs;
}

function mergeTwoRuns(first, second) {
  const out = [];
  let i = 0;
  let j = 0;
  while (i < first.length && j < second.length) {
    if (compareCodeUnit(first[i], second[j]) <= 0) {
      out.push(first[i++]);
    } else {
      out.push(second[j++]);
    }
  }
  while (i < first.length) out.push(first[i++]);
  while (j < second.length) out.push(second[j++]);
  return out;
}

function orderMergedKeys(baseKeys, oursKeys, theirsKeys, mergedKeys, pinFirst) {
  const keep = (key) => key !== pinFirst && mergedKeys.has(key);
  const baseOrder = baseKeys.filter(keep);
  const oursOrder = oursKeys.filter(keep);
  const theirsOrder = theirsKeys.filter(keep);
  const baseSet = new Set(baseOrder);

  const oursBase = oursOrder.filter((key) => baseSet.has(key));
  const theirsBase = theirsOrder.filter((key) => baseSet.has(key));
  const oursReordered = !sameStringArray(baseOrder, oursBase);
  const theirsReordered = !sameStringArray(baseOrder, theirsBase);

  const backbone = !oursReordered && theirsReordered ? theirsBase : oursBase;

  const oursSet = new Set(oursOrder);
  const oursRuns = collectAnchoredRuns(oursOrder, baseSet, () => true);
  const theirsRuns = collectAnchoredRuns(theirsOrder, baseSet, (key) => !oursSet.has(key));

  const ordered = [];
  if (pinFirst !== undefined && mergedKeys.has(pinFirst)) {
    ordered.push(pinFirst);
  }

  const emitSlot = (anchor) => {
    const oRun = oursRuns.get(anchor) ?? [];
    const tRun = theirsRuns.get(anchor) ?? [];
    if (oRun.length === 0) {
      ordered.push(...tRun);
    } else if (tRun.length === 0) {
      ordered.push(...oRun);
    } else {
      ordered.push(...mergeTwoRuns(oRun, tRun));
    }
  };

  emitSlot(START_ANCHOR);
  for (const key of backbone) {
    ordered.push(key);
    emitSlot(key);
  }

  return ordered;
}

function mergeMap({
  section,
  baseMap,
  oursMap,
  theirsMap,
  equals,
  clone,
  pinFirst,
  mergeNested,
  conflicts,
}) {
  const baseKeys = Object.keys(baseMap);
  const oursKeys = Object.keys(oursMap);
  const theirsKeys = Object.keys(theirsMap);
  const allKeys = new Set([...baseKeys, ...oursKeys, ...theirsKeys]);
  const mergedValues = new Map();

  for (const key of allKeys) {
    const hasB = Object.hasOwn(baseMap, key);
    const hasO = Object.hasOwn(oursMap, key);
    const hasT = Object.hasOwn(theirsMap, key);
    const b = baseMap[key];
    const o = oursMap[key];
    const t = theirsMap[key];

    if (!hasB) {
      if (hasO && !hasT) {
        mergedValues.set(key, clone(o));
      } else if (!hasO && hasT) {
        mergedValues.set(key, clone(t));
      } else if (hasO && hasT) {
        if (equals(o, t)) {
          mergedValues.set(key, clone(o));
        } else {
          conflicts.push({
            path: `${section}[${JSON.stringify(key)}]`,
            reason: "both sides added different values",
          });
        }
      }
      continue;
    }

    if (!hasO && !hasT) {
      continue;
    }
    if (!hasO && hasT) {
      if (!equals(b, t)) {
        conflicts.push({
          path: `${section}[${JSON.stringify(key)}]`,
          reason: "ours deleted while theirs modified",
        });
      }
      continue;
    }
    if (hasO && !hasT) {
      if (!equals(b, o)) {
        conflicts.push({
          path: `${section}[${JSON.stringify(key)}]`,
          reason: "theirs deleted while ours modified",
        });
      }
      continue;
    }

    const oursUnchanged = equals(b, o);
    const theirsUnchanged = equals(b, t);
    if (oursUnchanged && theirsUnchanged) {
      mergedValues.set(key, clone(b));
    } else if (!oursUnchanged && theirsUnchanged) {
      mergedValues.set(key, clone(o));
    } else if (oursUnchanged && !theirsUnchanged) {
      mergedValues.set(key, clone(t));
    } else if (equals(o, t)) {
      mergedValues.set(key, clone(o));
    } else if (mergeNested) {
      mergedValues.set(key, mergeNested(key, b, o, t));
    } else {
      conflicts.push({
        path: `${section}[${JSON.stringify(key)}]`,
        reason: "both sides modified differently",
      });
    }
  }

  const orderedKeys = orderMergedKeys(baseKeys, oursKeys, theirsKeys, mergedValues, pinFirst);
  const result = {};
  for (const key of orderedKeys) {
    setOwn(result, key, mergedValues.get(key));
  }
  return result;
}

export function mergeReviewLocks(base, ours, theirs) {
  const conflicts = [];

  const specs = mergeMap({
    section: "specs",
    baseMap: base.specs,
    oursMap: ours.specs,
    theirsMap: theirs.specs,
    equals: sameSpecLock,
    clone: cloneSpecLock,
    conflicts,
    mergeNested: (specFile, baseSpec, oursSpec, theirsSpec) =>
      mergeMap({
        section: `specs[${JSON.stringify(specFile)}]`,
        baseMap: baseSpec,
        oursMap: oursSpec,
        theirsMap: theirsSpec,
        equals: sameStringArray,
        clone: (hashes) => [...hashes],
        pinFirst: DOCUMENT_KEY,
        conflicts,
      }),
  });

  const contracts = mergeMap({
    section: "contracts",
    baseMap: base.contracts,
    oursMap: ours.contracts,
    theirsMap: theirs.contracts,
    equals: (a, b) => a === b,
    clone: (digest) => digest,
    conflicts,
  });

  const unproved = mergeMap({
    section: "unproved",
    baseMap: base.unproved,
    oursMap: ours.unproved,
    theirsMap: theirs.unproved,
    equals: sameAccepted,
    clone: cloneAccepted,
    conflicts,
  });

  if (conflicts.length > 0) {
    return { ok: false, conflicts };
  }

  return {
    ok: true,
    merged: {
      version: 1,
      specs,
      contracts,
      unproved,
    },
  };
}

export function mergeSpecLockFiles(basePath, oursPath, theirsPath, targetLabel = "spec/lock.json") {
  let baseRaw;
  let oursRaw;
  let theirsRaw;
  try {
    baseRaw = fs.readFileSync(basePath, "utf8");
    oursRaw = fs.readFileSync(oursPath, "utf8");
    theirsRaw = fs.readFileSync(theirsPath, "utf8");
  } catch (error) {
    const detail = error instanceof Error ? error.message : String(error);
    return { ok: false, error: `${targetLabel}: failed to read merge inputs (${detail})` };
  }

  const baseParsed = parseReviewLock(baseRaw, `${targetLabel} (base)`, { allowEmpty: true });
  if (!baseParsed.ok) return { ok: false, error: baseParsed.error };

  const oursParsed = parseReviewLock(oursRaw, `${targetLabel} (ours)`);
  if (!oursParsed.ok) return { ok: false, error: oursParsed.error };

  const theirsParsed = parseReviewLock(theirsRaw, `${targetLabel} (theirs)`);
  if (!theirsParsed.ok) return { ok: false, error: theirsParsed.error };

  const result = mergeReviewLocks(baseParsed.value, oursParsed.value, theirsParsed.value);
  if (!result.ok) {
    return result;
  }

  fs.writeFileSync(oursPath, formatReviewLock(result.merged), "utf8");
  return { ok: true, merged: result.merged };
}

function readLocalGitConfig(cwd, key) {
  const res = spawnSync("git", ["config", "--local", "--get", key], {
    cwd,
    encoding: "utf8",
    stdio: ["ignore", "pipe", "ignore"],
  });
  return res.status === 0 ? res.stdout.trim() : undefined;
}

export function installMergeDriver(cwd = process.cwd()) {
  if (process.env.npm_command === "pack") {
    return { ok: true, changed: false, skipped: "pack" };
  }
  const inside = spawnSync("git", ["rev-parse", "--is-inside-work-tree"], {
    cwd,
    encoding: "utf8",
    stdio: ["ignore", "pipe", "ignore"],
  });
  if (inside.status !== 0 || inside.stdout.trim() !== "true") {
    return { ok: true, changed: false, skipped: "not-a-git-repo" };
  }
  const currentName = readLocalGitConfig(cwd, `${MERGE_DRIVER_KEY}.name`);
  const currentDriver = readLocalGitConfig(cwd, `${MERGE_DRIVER_KEY}.driver`);
  let changed = false;
  if (currentName !== MERGE_DRIVER_NAME) {
    execFileSync("git", ["config", "--local", `${MERGE_DRIVER_KEY}.name`, MERGE_DRIVER_NAME], {
      cwd,
      stdio: "ignore",
    });
    changed = true;
  }
  if (currentDriver !== MERGE_DRIVER_COMMAND) {
    execFileSync("git", ["config", "--local", `${MERGE_DRIVER_KEY}.driver`, MERGE_DRIVER_COMMAND], {
      cwd,
      stdio: "ignore",
    });
    changed = true;
  }
  return { ok: true, changed };
}

function main(argv) {
  if (argv.length === 1 && argv[0] === "--install") {
    const installed = installMergeDriver(process.cwd());
    if (!installed.ok) {
      process.stderr.write(`merge-spec-lock: failed to register git merge driver\n`);
      return 1;
    }
    return 0;
  }

  if (argv.length < 3 || argv.length > 4) {
    process.stderr.write(
      "Usage:\n"
      + "  node scripts/merge-spec-lock.mjs --install\n"
      + "  node scripts/merge-spec-lock.mjs <base> <ours> <theirs> [path]\n",
    );
    return 1;
  }

  const [basePath, oursPath, theirsPath, targetLabel = "spec/lock.json"] = argv;
  const result = mergeSpecLockFiles(basePath, oursPath, theirsPath, targetLabel);
  if (result.ok) {
    return 0;
  }
  if ("error" in result) {
    process.stderr.write(`merge-spec-lock: ${result.error}\n`);
    return 1;
  }
  process.stderr.write(
    `merge-spec-lock: ${targetLabel} has ${result.conflicts.length} conflict(s):\n`
    + result.conflicts.map((conflict) => `  - ${conflict.path}: ${conflict.reason}`).join("\n")
    + "\n",
  );
  return 1;
}

const isEntrypoint = process.argv[1] !== undefined
  && path.resolve(process.argv[1]) === path.resolve(fileURLToPath(import.meta.url));

if (isEntrypoint) {
  process.exitCode = main(process.argv.slice(2));
}
