import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { after, describe, test } from "node:test";
import { parse as parseYaml } from "yaml";
import { act } from "../action.ts";
import { entry, recall, store } from "../cache.ts";
import { parseIrJson } from "../gen/types.ts";
import { modules } from "../parse.ts";
import { generated, readSpecs } from "../pipeline.ts";
import { bin, exec } from "../run.ts";
import { harnessFiles, simulate } from "../simulate.ts";
import { sha } from "../util.ts";

const EXAMPLES = "vibestack/examples";
const TASK_PREFIX = "//#selftest:examples:";

export function exampleNames(root: string): string[] {
  return fs.readdirSync(path.join(root, EXAMPLES), { withFileTypes: true })
    .filter((entry) => entry.isDirectory())
    .map((entry) => entry.name)
    .sort();
}

export async function exampleCheckKeys(root: string, turbo: string, selected?: readonly string[]): Promise<Map<string, string>> {
  const names = selected ? [...selected] : exampleNames(root);
  if (!names.length) return new Map();
  const taskIds = names.map((name) => `${TASK_PREFIX}${name}`);
  const planned = await exec(turbo, ["run", ...taskIds, "--dry=json", "--cache=local:w"], root, { ...process.env, TURBO_TELEMETRY_DISABLED: "1" });
  assert.equal(planned.status, 0, planned.stderr);
  const Schema = await import("effect/Schema");
  const plan = Schema.decodeUnknownSync(Schema.Struct({
    globalCacheInputs: Schema.Record(Schema.String, Schema.Unknown),
    tasks: Schema.Array(Schema.Struct({
      taskId: Schema.String,
      hashOfExternalDependencies: Schema.String,
      inputs: Schema.Record(Schema.String, Schema.String),
      command: Schema.String,
      dependencies: Schema.Array(Schema.String),
      envMode: Schema.String,
      environmentVariables: Schema.Record(Schema.String, Schema.Unknown),
      resolvedTaskDefinition: Schema.Struct({ cache: Schema.Boolean }),
    })),
  }))(JSON.parse(planned.stdout));
  const result = new Map<string, string>();
  for (const name of names) {
    const task = plan.tasks.find(({ taskId }) => taskId === `${TASK_PREFIX}${name}`);
    assert.ok(task, `${TASK_PREFIX}${name}`);
    if (task.dependencies.some((dep) => dep !== "vibestack#build") || !task.resolvedTaskDefinition.cache) continue;
    if (fs.existsSync(path.join(root, EXAMPLES, name, "test/__traces__/bombadil"))) continue;
    const { inputs, ...settings } = task;
    const sorted = Object.entries(inputs).sort(([a], [b]) => a.localeCompare(b));
    result.set(name, sha(JSON.stringify(plan.globalCacheInputs), JSON.stringify(settings), JSON.stringify(sorted)));
  }
  return result;
}

function rootStoreDir(project: string): string | undefined {
  const manifest = path.join(project, "node_modules/.modules.yaml");
  if (!fs.existsSync(manifest)) return undefined;
  const parsed = parseYaml(fs.readFileSync(manifest, "utf8")) as { storeDir?: unknown } | null;
  return typeof parsed?.storeDir === "string" && path.isAbsolute(parsed.storeDir) ? parsed.storeDir : undefined;
}

export async function verifySimulatorParity(label: string, root: string, quint: string): Promise<{ typechecked: number; simulated: number }> {
  const apart = (files: Record<string, { text: string }>) => {
    const dir = fs.realpathSync(fs.mkdtempSync(path.join(root, "apart-")));
    for (const [file, { text }] of Object.entries(files)) {
      fs.mkdirSync(path.dirname(path.join(dir, file)), { recursive: true });
      fs.writeFileSync(path.join(dir, file), text);
    }
    return dir;
  };
  const traces = (dir: string, prefix = "") => Object.fromEntries(fs.readdirSync(dir)
    .filter((f) => f.startsWith(prefix) && f.endsWith(".itf.json"))
    .map((f) => [f.slice(prefix.length), fs.readFileSync(path.join(dir, f), "utf8").replace(/"description":"[^"]*","timestamp":\d+/, "")]));
  const memory = { root, fresh: true, used: new Set<string>() };
  const specs = readSpecs(root);
  fs.mkdirSync(path.join(root, "gen"), { recursive: true });
  for (const spec of specs) fs.writeFileSync(path.join(root, "gen", `${spec.name}.qnt`), spec.qnt);
  const checked = await Promise.all(specs.map(async (spec) => {
    const files = modules(spec, specs);
    const args = ["typecheck", "--out", "ir.json", `${spec.name}.qnt`];
    const dir = apart(files);
    const [cli, worker] = await Promise.all([
      exec(quint, args, dir),
      act(memory, "simulator", args, { tempPrefix: "vibestack-typecheck-" }, files),
    ]);
    const irText = worker.files["ir.json"];
    assert.deepEqual([worker.status, irText === fs.readFileSync(path.join(dir, "ir.json"), "utf8")], [cli.status, true], `${label}: ${spec.name}`);
    return { spec, ir: parseIrJson(irText) };
  }));
  const models = new Map();
  const prepared = [];
  for (const { spec, ir } of checked) {
    const model = generated(root, spec, ir, models);
    prepared.push({ spec, model });
  }
  const counts = await Promise.all(prepared.map(async ({ spec, model }) => {
    if (!model.harness.includes("val inv")) return { typechecked: 1, simulated: 0 };
    const harness = { memory, model, files: harnessFiles(spec, specs, model) };
    const run = await simulate(harness, "inv", 5, 50);
    const main = `${model.name}.run.qnt`;
    const reference = apart(harness.files);
    const said = await exec(quint, ["run", main, ...run.again.split(` gen/${main} `)[1].split(" "), "--n-traces", "5", "--out-itf", "cli-{seq}.itf.json"], reference);
    assert.equal(said.status, run.broken ? 1 : 0, `${label}: ${spec.name}: ${said.stderr}`);
    const written = traces(path.join(root, `gen/traces/${model.name}.inv.step`));
    assert.ok(Object.keys(written).length > 0, `${label}: ${spec.name}`);
    assert.deepEqual(written, traces(reference, "cli-"), `${label}: ${spec.name}: ${run.again}`);
    return { typechecked: 1, simulated: 1 };
  }));
  return {
    typechecked: counts.reduce((sum, item) => sum + item.typechecked, 0),
    simulated: counts.reduce((sum, item) => sum + item.simulated, 0),
  };
}

async function verifyExampleSimulatorParity(project: string, name: string, onCleanup: (fn: () => void) => void): Promise<void> {
  const specSource = path.join(project, EXAMPLES, name, "spec");
  if (!fs.existsSync(specSource)) return;
  const quint = path.join(project, "node_modules/.bin", process.platform === "win32" ? "quint.cmd" : "quint");
  const root = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), `spec-example-parity-${name}-`)));
  onCleanup(() => fs.rmSync(root, { recursive: true, force: true }));
  fs.cpSync(specSource, path.join(root, "spec"), { recursive: true, mode: fs.constants.COPYFILE_FICLONE });
  const { typechecked, simulated } = await verifySimulatorParity(name, root, quint);
  assert.ok(typechecked >= 1 && simulated >= 1, `${name}: ${JSON.stringify({ typechecked, simulated })}`);
}

if (import.meta.main) describe("the standalone examples", { concurrency: Math.min(4, os.availableParallelism()) }, () => {
  const project = path.resolve(import.meta.dirname, "../..");
  const turbo = () => bin("turbo", project);
  const storeDir = rootStoreDir(project);
  const completed: { name: string; key: string; memory: { root: string; fresh: boolean; used: Set<string> }; receipt: Awaited<ReturnType<typeof entry>> }[] = [];
  after(async () => {
    if (!completed.length) return;
    const current = await exampleCheckKeys(project, turbo(), completed.map((item) => item.name));
    for (const item of completed) if (current.get(item.name) === item.key) store(item.memory, item.receipt, true);
  });
  for (const name of exampleNames(project)) {
    test(`the ${name} example installs from its own lock file and passes its check with --frozen against its committed spec/lock.json, its page explored where it has one`, async (context) => {
      const example = path.join(project, EXAMPLES, name);
      const memory = { root: example, fresh: false, used: new Set<string>() };
      const key = (await exampleCheckKeys(project, turbo(), [name])).get(name);
      const receipt = key ? await entry(example, "tests", "standalone example check", { inputs: key }) : undefined;
      if (receipt && recall(memory, receipt) === true) {
        context.diagnostic("Reused a complete standalone install and check for these inputs");
        return;
      }
      const isNodeExample = fs.existsSync(path.join(example, "package.json"));
      const specCli = path.join(project, "vibestack/spec.ts");
      const runVibestack = (args: string[]) => exec(process.execPath, [specCli, ...args], example);

      if (isNodeExample) {
        const pnpm = process.platform === "win32" ? "pnpm.cmd" : "pnpm";
        const hasOwnWorkspace = fs.existsSync(path.join(example, "pnpm-workspace.yaml"));
        const installArgs = [
          "install",
          "--frozen-lockfile",
          "--prefer-offline",
          ...(hasOwnWorkspace ? [] : ["--ignore-workspace"]),
          ...(storeDir ? ["--store-dir", storeDir] : []),
        ];
        const installed = await exec(pnpm, installArgs, example);
        assert.equal(installed.status, 0, installed.stdout + installed.stderr);
        const checked = await exec(pnpm, ["check", "--frozen"], example);
        assert.equal(checked.status, 0, `${checked.stdout}${checked.stderr}`.trim().split("\n").slice(-80).join("\n"));
      } else {
        if (fs.existsSync(path.join(example, "pyproject.toml"))) {
          const uvSetup = await exec("uv", ["sync", "--locked", "--dev"], example);
          assert.equal(uvSetup.status, 0, uvSetup.stdout + uvSetup.stderr);
        }
        const checked = await exec(process.execPath, [specCli, "check", "--frozen"], example);
        assert.equal(checked.status, 0, `${checked.stdout}${checked.stderr}`.trim().split("\n").slice(-80).join("\n"));
      }
      const postChecks: Promise<void>[] = [];
      if (fs.existsSync(path.join(example, "emulators/manifest.json"))) {
        postChecks.push(
          runVibestack(["emulate", "status", "--json"]).then((emuStatus) => {
            assert.equal(emuStatus.status, 0, `${emuStatus.stdout}${emuStatus.stderr}`);
            const parsed = JSON.parse(emuStatus.stdout) as { ok?: boolean; summary?: { stale?: number } };
            assert.equal(parsed.ok, true, `${name} emulate status: ${emuStatus.stdout}`);
            assert.equal(parsed.summary?.stale, 0, `${name} has stale emulators: ${emuStatus.stdout}`);
          }),
          runVibestack(["emulate", "audit", "--json"]).then((emuAudit) => {
            assert.equal(emuAudit.status, 0, `${emuAudit.stdout}${emuAudit.stderr}`);
            assert.equal((JSON.parse(emuAudit.stdout) as { ok?: boolean }).ok, true, `${name} emulate audit: ${emuAudit.stdout}`);
          }),
        );
      }
      if (!isNodeExample || fs.existsSync(path.join(example, "vibestack.json"))) {
        postChecks.push(
          runVibestack(["qa", "run", "--json"]).then((qa) => {
            assert.equal(qa.status, 0, `${qa.stdout}${qa.stderr}`);
            assert.equal((JSON.parse(qa.stdout) as { ok?: boolean }).ok, true, `${name} qa run: ${qa.stdout}`);
          }),
        );
      }
      await Promise.all(postChecks);
      if (receipt && key) completed.push({ name, key, memory, receipt });
    });
    if (name !== "order") {
      test(`the ${name} example simulator workers write the IR quint typecheck writes and the traces quint run writes byte for byte`, async (context) => {
        await verifyExampleSimulatorParity(project, name, (fn) => context.after(fn));
      });
    }
  }
});
