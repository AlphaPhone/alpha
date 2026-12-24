import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { Readable } from "node:stream";
import { describe, expect, it } from "vitest";
import { EXIT_UNAVAILABLE } from "../machine.ts";
import { parseRemoteProject, requirementsFor } from "../project.ts";
import { boxFor, git, jobKey, laptopFor, read, registerCleanup, sleep, startRun, text, until, write } from "./helpers.ts";

registerCleanup();

describe("run links: client and transport", () => {
  it("stops a check that has written nothing for its stallMinutes though the runner wrote about it meanwhile: only the command's own output is its progress", async () => {
    const { dir, home, bare, request, worktree } = boxFor("echo started; sleep 200; touch late");
    write(dir, "a.txt", "b\n");
    git(dir, "commit", "-qam", "next");
    const state = git(dir, "rev-parse", "HEAD"), ref = "refs/vs/k/incoming/2";
    const move = await startRun(home, "quiet-2", { ...request, state, tree: git(dir, "rev-parse", "HEAD^{tree}"), argv: ["true"], job: jobKey("e2") });
    await until(() => move.find("need"), "the second runner to request the new files");
    git(dir, "push", "-q", bare, `${state}:${ref}`);

    const project = parseRemoteProject({ setup: [], include: [], node: process.versions.node, commands: { check: { stallMinutes: 0.15 } } }, "vibestack.json: remote", "strict");
    const check = await startRun(home, "quiet-1", { ...request, script: "check", needs: requirementsFor([project], "check"), job: jobKey("e1") });
    await until(() => (text(check.frames()).includes("started") ? true : undefined), "the check to start");
    // Half a stall window in, another command moves the worktree to other files: the runner tells the check's client.
    await sleep(4_000);
    move.send({ t: "pushed", state, ref }, 2);
    const moved = await until(() => move.find("exit"), "the second command to finish");
    move.send({ t: "bye" }, 3);
    const exit = await until(() => check.find("exit"), "the exit frame", 240_000);
    const record = exit.frame.t === "exit" ? exit.frame.record : null;
    check.send({ t: "bye" }, 2);
    await Promise.all([move.closed, check.closed]);
    expect(moved.frame.t === "exit" && moved.frame.record.exitCode).toBe(0);
    const told = text(check.frames(), "err");
    expect(told).toContain("[remote] another command moved this worktree to other files on the box");
    expect(told).toContain("[remote] stopped: nothing written and under 1 s of CPU used in 0 minutes; a longer wait is remote.commands.check.stallMinutes");
    expect({ outcome: record?.outcome, stoppedAtItsWindow: record !== null && record.durationMs < 20_000, late: fs.existsSync(path.join(worktree, "late")) })
      .toEqual({ outcome: "cancelled", stoppedAtItsWindow: true, late: false });
  }, 600_000);

  it.concurrent("wakes a boat box that answers but is shutting down and runs the command once it is back, reports a box that stays down as unavailable, having run nothing on either, and runs on a VM over ssh that only looks like one", async () => {
    // A boat sandbox whose user lingers, with a boat CLI that cannot say what state the sandbox is in.
    const lingers = (home: string) => {
      write(home, `linger/${os.userInfo().username}`, "");
      write(home, "fakebin/boat", "#!/bin/sh\nexit 1\n");
      fs.chmodSync(path.join(home, "fakebin", "boat"), 0o755);
    };
    const sshEnv = 'VS_LINGER_DIR="$BOX/linger" XDG_RUNTIME_DIR="$BOX/run"';
    const boxEnv = `BOAT_ID=bx_test PATH="$BOX/fakebin:$PATH" ${sshEnv}`;
    const command = 'echo ran; echo once >> "$HOME/ran"';
    const woken = laptopFor({}, { boxEnv, control: '[ "$2" != exit ] || { mkdir -p "$BOX/run" && : > "$BOX/run/bus"; }' });
    const stuck = laptopFor({}, { boxEnv });
    const vm = laptopFor({}, { boxEnv: sshEnv });
    lingers(woken.home);
    lingers(stuck.home);
    lingers(vm.home);
    const run = woken.client(command);
    const refused = stuck.client(command);
    const plain = vm.client(command);
    const [runCode, refusedCode, plainCode] = await Promise.all([run.code, refused.code, plain.code]);
    expect({ code: runCode, out: run.said.out, ran: read(woken.home, "ran") }).toEqual({ code: 0, out: "ran\n", ran: "once\n" });
    expect(run.said.err).toContain("[remote] the box is shutting down: its user services are gone; waking it and starting over");
    expect({ code: refusedCode, out: refused.said.out, ran: fs.existsSync(path.join(stuck.home, "ran")), runs: fs.existsSync(path.join(stuck.home, ".vibestack", "runs")) })
      .toEqual({ code: EXIT_UNAVAILABLE, out: "", ran: false, runs: false });
    expect(refused.said.err).toContain("[remote] no box available: the box is shutting down: its user services are gone");
    expect({ code: plainCode, out: plain.said.out, ran: read(vm.home, "ran") }).toEqual({ code: 0, out: "ran\n", ran: "once\n" });
  }, 300_000);

  it.concurrent("holds back a large piped input until the box takes it, also when it was read while a box that had lost its agent got it again, and delivers all of it", async () => {
    const { home, vsr } = laptopFor({}, {
      stdin: "pipe",
      before: `case "$*" in
  "bash -s --"*) cat > /dev/null; : > "$BOX/preparing"; sleep 5; echo ok; exit 0 ;;
  *" run "*) [ -f "$BOX/preparing" ] || exit 199
    : > "$BOX/again"; while [ ! -f "$BOX/go" ]; do sleep 0.2; done ;;
esac`,
    });
    const total = 40 * 1024 * 1024;
    const run = vsr("wc", "-c");
    let taken = 0;
    await until(() => (fs.existsSync(path.join(home, "preparing")) ? true : undefined), "the box to be prepared again");
    Readable.from((function* () { for (; taken < total; taken += 65_536) yield Buffer.alloc(65_536); })()).pipe(run.child.stdin!);
    await until(() => (fs.existsSync(path.join(home, "again")) ? true : undefined), "the run to start over");
    await sleep(3_000);
    const takenEarly = taken;
    write(home, "go", "");
    expect({ code: await run.code, delivered: Number(run.said.out), bounded: takenEarly < 12 * 1024 * 1024 })
      .toEqual({ code: 0, delivered: total, bounded: true });
  }, 300_000);

  it.concurrent("prepares a box once when two commands reach it unprepared at the same time, and clears the git index and ref locks a stopped box left", async () => {
    const { home, dir, client, boxWorktree } = laptopFor({}, {
      prepared: false,
      before: 'case "$*" in "bash -s --"*) echo bootstrap >> "$BOX/bootstraps"; cat > /dev/null; sleep 2; echo ok; exit 0 ;; esac',
    });
    const [one, two] = [client("echo one"), client("echo two")];
    expect([await one.code, one.said.out, (await one.code) === 0 ? "" : one.said.err, await two.code, two.said.out, (await two.code) === 0 ? "" : two.said.err]).toEqual([0, "one\n", "", 0, "two\n", ""]);
    expect(read(home, "bootstraps")).toBe("bootstrap\n");
    // A box stopped in the middle of a git reset or a ref update leaves the worktree's index.lock or a ref lock behind: once it is old, the next run clears it.
    const bare = path.join(home, ".vibestack", "repos", fs.readdirSync(path.join(home, ".vibestack", "repos")).find((name) => name.endsWith(".git"))!);
    const locks = [
      path.join(path.resolve(boxWorktree(), read(boxWorktree(), ".git").replace(/^gitdir:\s*/, "").trim()), "index.lock"),
      path.join(bare, "refs", "vs", path.basename(boxWorktree()), "in.lock"),
      path.join(bare, "packed-refs.lock"),
    ];
    for (const lock of locks) {
      fs.writeFileSync(lock, "");
      fs.utimesSync(lock, new Date(Date.now() - 3_600_000), new Date(Date.now() - 3_600_000));
    }
    git(dir, "commit", "-q", "--allow-empty", "-m", "moves HEAD, so the box resets its worktree");
    const after = client("echo after");
    expect([await after.code, after.said.out]).toEqual([0, "after\n"]);
  }, 300_000);
});
