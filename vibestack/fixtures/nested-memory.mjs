import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import fs from "node:fs";
import path from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { lease } from "./memory.ts";
import { exec, serve } from "./run.ts";

const root = import.meta.dirname;
const marker = (name) => path.join(root, name);
const until = async (ready, signal) => {
  while (!ready()) await delay(10, undefined, { signal });
};
const command = (args, key, signal) => exec(process.execPath, args, root, undefined, undefined, signal, 1, { memoryKey: key });

if (process.argv[2] === "parent") {
  fs.writeFileSync(marker("parent-started"), "");
  await until(() => fs.existsSync(marker("child-requested")), AbortSignal.timeout(30_000));
  const child = await command(["-e", "process.stdout.write('nested')"], "child");
  assert.equal(child.stdout, "nested");
  fs.writeFileSync(marker("child-finished"), "");
} else if (process.argv[2] === "hold") {
  const held = await lease("parent");
  held.track(process.pid);
  process.send("ready");
  await once(process, "message");
  held.release();
} else if (process.send) {
  process.on("message", () => {
    process.send({ stream: "stdout", chunk: fs.existsSync(marker("child-finished")) ? "worker next" : "worker early" });
    process.send({ status: 0 });
  });
  process.send({ ready: true });
} else {
  const signal = AbortSignal.timeout(30_000);
  const owner = {};
  const worker = path.join(root, "scenario.mjs");
  const job = { cwd: root, args: ["typecheck"] };
  const active = command([worker, "parent"], "parent", signal);
  await until(() => fs.existsSync(marker("parent-started")), signal);
  const later = serve(owner, worker, [], process.env, job, signal, 1, "", "queued");
  const cancel = new AbortController();
  const cancelled = command(["-e", "require('node:fs').writeFileSync('cancelled-started', '')"], "queued", cancel.signal);
  await new Promise((resume) => setImmediate(resume));
  cancel.abort();
  fs.writeFileSync(marker("child-requested"), "");
  const [outer, next, stopped] = await Promise.all([active, later, cancelled]);
  assert.equal(outer.status, 0, JSON.stringify(outer));
  assert.equal(next.stdout, "worker next", JSON.stringify(next));
  assert.ok(stopped.stopped);
  assert.ok(!fs.existsSync(marker("cancelled-started")));
  assert.equal((await serve(owner, worker, [], process.env, job, signal, 1, "", "queued")).stdout, "worker next");

  const other = spawn(process.execPath, [worker, "hold"], { stdio: ["ignore", "inherit", "inherit", "ipc"] });
  const closed = once(other, "exit");
  try {
    await once(other, "message", { signal });
    fs.writeFileSync(marker("group/memory.current"), String(900 * 1024 ** 2));
    const abort = new AbortController();
    const denied = command(["-e", "require('node:fs').writeFileSync('memory-cancelled-started', '')"], "queued", abort.signal);
    const waiting = () => fs.globSync(path.join(root, "memory/leases/**/*.json")).some((file) => {
      const record = JSON.parse(fs.readFileSync(file, "utf8"));
      return record.owner === process.pid && record.key === "queued" && record.waiting;
    });
    await until(waiting, signal);
    abort.abort();
    assert.ok((await denied).stopped);
    assert.ok(!waiting() && !fs.existsSync(marker("memory-cancelled-started")));
    fs.writeFileSync(marker("group/memory.current"), "0");
    assert.equal((await command(["-e", "process.stdout.write('released')"], "child", signal)).stdout, "released");
  } finally {
    if (other.connected) other.send("release");
    await closed;
  }
}
