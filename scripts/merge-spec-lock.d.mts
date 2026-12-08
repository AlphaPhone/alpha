export interface AcceptedEntry {
  text: string;
  unproved: string[];
}

export interface ReviewLock {
  version: 1;
  specs: Record<string, Record<string, string[]>>;
  contracts: Record<string, string>;
  unproved: Record<string, AcceptedEntry>;
}

export interface MergeConflict {
  path: string;
  reason: string;
}

export const MERGE_DRIVER_KEY: string;
export const MERGE_DRIVER_NAME: string;
export const MERGE_DRIVER_COMMAND: string;

export function emptyReviewLock(): ReviewLock;

export function parseReviewLock(
  raw: string,
  label?: string,
  options?: { allowEmpty?: boolean },
): { ok: true; value: ReviewLock } | { ok: false; error: string };

export function formatReviewLock(lock: ReviewLock): string;

export function mergeReviewLocks(
  base: ReviewLock,
  ours: ReviewLock,
  theirs: ReviewLock,
): { ok: true; merged: ReviewLock } | { ok: false; conflicts: MergeConflict[] };

export function mergeSpecLockFiles(
  basePath: string,
  oursPath: string,
  theirsPath: string,
  targetLabel?: string,
): { ok: true; merged: ReviewLock } | { ok: false; conflicts: MergeConflict[] } | { ok: false; error: string };

export function installMergeDriver(
  cwd?: string,
): { ok: true; changed: boolean; skipped?: string };
