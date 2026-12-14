import { execFileSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { expect, test } from "vitest";
import type { Adb } from "../src/commands/qa/device-adb.ts";
import { readTurn } from "../src/commands/qa/device-store.ts";

function read(capture: Adb["capture"], rootDir = os.tmpdir()) {
  return readTurn({ adb: { capture }, rootDir, stateDir: "/synthetic", prompt: "test", since: 0 });
}

test("overlapping store reads isolate private copies and remove partial captures and broken archives", async () => {
  const dirs: string[] = [];
  await expect(read(async (_, first) => {
    dirs.push(path.dirname(first));
    fs.writeFileSync(first, "partial capture");
    await expect(read(async (_, second) => {
      dirs.push(path.dirname(second));
      await fs.promises.writeFile(second, "invalid archive");
    })).rejects.toThrow();
    expect(fs.readFileSync(first, "utf8")).toBe("partial capture");
    expect(fs.statSync(path.dirname(first)).mode & 0o077).toBe(0);
    throw new Error("capture interrupted");
  })).rejects.toThrow("capture interrupted");
  expect(new Set(dirs).size).toBe(2);
  expect(dirs.filter((dir) => fs.existsSync(dir))).toEqual([]);
});

test("a captured store link cannot remove another directory's PID file and an unopenable store is discarded", async () => {
  using root = fs.mkdtempDisposableSync(path.join(os.tmpdir(), "alpha-qa-store-test-"));
  const data = path.join(root.path, "store-v4");
  const pid = path.join(root.path, "postmaster.pid");
  fs.writeFileSync(pid, "unrelated");
  fs.symlinkSync(root.path, data, "dir");
  const dirs: string[] = [];
  const capture: Adb["capture"] = (_, file) => {
    dirs.push(path.dirname(file));
    execFileSync("tar", ["-C", root.path, "-cf", file, "store-v4"]);
    return Promise.resolve();
  };
  await expect(read(capture, root.path)).rejects.toThrow("store-v4 must be a directory");
  expect(fs.readFileSync(pid, "utf8")).toBe("unrelated");
  fs.unlinkSync(data);
  fs.mkdirSync(data);
  fs.writeFileSync(path.join(data, "postmaster.pid"), "captured");
  const driver = path.join(root.path, "node_modules/@electric-sql/pglite");
  fs.mkdirSync(driver, { recursive: true });
  fs.writeFileSync(path.join(driver, "package.json"), JSON.stringify({ exports: {} }));
  await expect(read(capture, root.path)).rejects.toThrow(/pglite/i);
  expect(fs.readFileSync(path.join(data, "postmaster.pid"), "utf8")).toBe("captured");
  expect(dirs.filter((dir) => fs.existsSync(dir))).toEqual([]);
});
