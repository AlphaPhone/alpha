// spec/app/image/index.md, "Story: Stage Alpha into an image"
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { expect, onTestFinished, test, vi } from "vitest";
import { runGcpAosp, type GcpAospFlags, type GcpAospTarget } from "../src/commands/alpha-next-gcp-aosp.ts";
import { digest, pinDevelopmentServiceSigner } from "../src/commands/alpha-next-gcp-inputs.ts";
import { HEADLESS_CORE_APK_NAME, PIXEL_NATIVE_SUITE_ENTRIES } from "../src/commands/pixel-native-suite.ts";
import { createRecorder } from "./helpers.ts";

const releaseSigner = "edbfcacb1da689008bf4e7d675176c302decf83161a877eb8b1de4ffae0445ed";
const debugSigner = "7".repeat(64);
const root = path.resolve(import.meta.dirname, "../../..");
const builderImage = "https://www.googleapis.com/compute/v1/projects/alpha-test/global/images/alpha-pixel-builder-" + "a".repeat(40);

function failure(result: ReturnType<typeof runGcpAosp>): string {
  if (result.ok) throw new Error("Expected a preflight refusal");
  return result.message;
}

const runtimeEntries = (...abis: string[]) => abis.flatMap((abi) =>
  ["libeliza_node.so", "libparadeevoicejni.so", "libelizainference.so", "libc++_shared.so"].map((name) => `lib/${abi}/${name}`));
const universalEntries = runtimeEntries("arm64-v8a", "x86_64");

function fixture(target: GcpAospTarget = "pixel10a") {
  const cwd = fs.mkdtempSync(path.join(os.tmpdir(), "native-aosp-"));
  onTestFinished(() => { vi.unstubAllEnvs(); fs.rmSync(cwd, { recursive: true, force: true }); });
  const file = (name: string) => path.join(cwd, name);
  const binary = (name: string, body: string) => fs.writeFileSync(file(name), "#!/bin/sh\nset -eu\n" + body + "\n", { mode: 0o700 });
  const ctx = { rootDir: cwd, cwd, io: createRecorder().io, json: true };
  for (const name of [
    ".eliza/packages/os/aosp/aosp.lock.json", "apps/app/aosp/pixel10a-release.json", "apps/app/aosp/pixel10a-ota-channel.json",
    "apps/app/aosp/headless-runtime.json", "apps/app/aosp/cuttlefish.json", "apps/app/aosp/sandboxed-play/gmscompat-pin.json", "apps/app/aosp/signing/release-signer.json",
  ]) {
    fs.mkdirSync(path.dirname(file(name)), { recursive: true });
    fs.copyFileSync(path.join(root, name), file(name));
  }
  const flags: GcpAospFlags = {
    target, action: "provision", instance: "alpha-test-builder", project: "alpha-test", zone: "us-east1-b",
    bucket: "gs://alpha-test-builds/path", serviceAccount: "native-builder@alpha-test.iam.gserviceaccount.com",
    builderImage, builderImageId: "12345", spot: false, dryRun: false, machine: undefined, out: undefined,
    launcherApk: "launcher.apk", launcherManifest: "published.json", apkDir: "suite",
  };

  binary("gcloud", String.raw`printf '%s\n' "$*" >> calls
case "$*" in
  'compute images describe '*) echo 12345 ;;
  'storage cp --if-generation-match=0 '*) cp "$4" inputs.tar.gz ;;
  'compute instances create '*)
    for arg do
      case "$arg" in
        --metadata-from-file=*) test -f "${'${'}arg#*startup-script=}";;
        --metadata=*) owner=${'${'}arg#*alpha-build-owner=}; owner=${'${'}owner%%,*}; target=${'${'}arg#*alpha-build-target=};;
      esac
    done
    printf '{"id":"987","metadata":{"items":[{"key":"alpha-build-owner","value":"%s"},{"key":"alpha-build-target","value":"%s"}]}}' "$owner" "$target" > vm ;;
  'compute instances describe '*) cat vm ;;
  'compute disks describe '*) echo 12345 ;;
  'compute instances delete '*) touch deleted ;;
  'storage cp '*) for output do :; done; cp artifacts/* "$output" ;;
  *) exit 16 ;;
esac`);
  vi.stubEnv("PATH", cwd + path.delimiter + (process.env.PATH ?? ""));
  expect(execFileSync("which", ["gcloud"], { encoding: "utf8" }).trim()).toBe(file("gcloud"));
  const run = (extra: Partial<GcpAospFlags> = {}) => runGcpAosp({ ...flags, ...extra }, ctx);
  const calls = () => fs.existsSync(file("calls")) ? fs.readFileSync(file("calls"), "utf8") : "";

  function inputs(development = false, entries = development ? universalEntries : runtimeEntries(target === "pixel10a" ? "arm64-v8a" : "x86_64")) {
    const git = (...args: string[]) => execFileSync("git", args, { cwd, encoding: "utf8" }).trim();
    git("init", "--quiet");
    git("add", "apps");
    for (const message of ["initial", "source"]) {
      git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false",
        "commit", "--quiet", "--allow-empty", "-m", message);
    }
    const sourceSha = git("rev-parse", "HEAD");
    const core = "ai.alphacompute.alphaphone";
    const apks = [{ signedAsset: HEADLESS_CORE_APK_NAME, applicationId: core }, ...PIXEL_NATIVE_SUITE_ENTRIES];
    fs.mkdirSync(file("suite"));
    fs.writeFileSync(file("suite/build-manifest.json"), JSON.stringify({
      sourceSha, includeHeadlessCore: true, headlessCoreApk: HEADLESS_CORE_APK_NAME, apkCount: apks.length,
    }));
    fs.writeFileSync(file("launcher.apk"), core);
    fs.writeFileSync(file("published.json"), JSON.stringify({
      schema: "alpha-update/v1", variant: "launcher", apkUrl: "https://example.invalid/launcher.apk",
      versionCode: 1234, sizeBytes: core.length, sha256: digest(file("launcher.apk")), signerSha256: releaseSigner,
    }));
    const sums = apks.map(({ signedAsset, applicationId }) => {
      const debugName = applicationId === core ? "app-core-debug.apk"
        : applicationId.includes(".os.") ? signedAsset.replace("-release.apk", "-debug.apk") : applicationId.split(".").at(-1)! + "-debug.apk";
      const apk = file("suite/" + (development ? debugName : signedAsset));
      fs.writeFileSync(apk, applicationId);
      return digest(apk) + "  " + signedAsset + "\n";
    });
    fs.writeFileSync(file("suite/SHA256SUMS.txt"), sums.join(""));
    if (development) {
      fs.unlinkSync(file("suite/build-manifest.json"));
      fs.unlinkSync(file("suite/SHA256SUMS.txt"));
      vi.stubEnv("FIXTURE_DEBUG", "1");
    }
    binary("unzip", entries.map((entry) => `echo '${entry}'`).join("\n"));
    binary("aapt2", String.raw`if [ "$2" = badging ]; then
  echo "package: name='$(cat "$3")' versionCode='1234'"
  if [ -n "${'${'}FIXTURE_DEBUG:-}" ]; then echo application-debuggable; fi
elif [ "$(basename "$3")" = launcher.apk ]; then echo android.intent.category.HOME
else echo '"ai.alphacompute.alphaphone" android.permission.BIND_AUTOFILL_SERVICE'; fi`);
    binary("apksigner", "echo 'Signer #1 certificate SHA-256 digest: " + (development ? debugSigner : releaseSigner) + "'");
  }
  return { run, cwd, file, inputs, calls };
}

test("missing inputs, unsafe metadata, signer images and dry runs cannot reach gcloud", () => {
  const { run, file, calls } = fixture();
  for (const extra of [
    { diskType: "unknown" }, { machine: "c3-standard-44", diskType: "pd-standard" },
    { instance: undefined }, { project: undefined }, { zone: undefined }, { apkDir: undefined },
    { serviceAccount: undefined }, { launcherApk: undefined }, { launcherManifest: undefined }, { development: true }, { builderImageId: undefined },
    { bucket: "gs://alpha-test/$(touch unsafe)" }, { builderImage: builderImage.replace("builder", "signer") },
  ]) expect(run(extra).ok).toBe(false);
  expect(run({ action: "teardown" }).ok).toBe(false);
  expect(run({ dryRun: true }).ok).toBe(true);
  expect(run({ action: "bootstrap-script", dryRun: true, out: "out.sh" }).ok).toBe(true);
  expect(fs.existsSync(file("out.sh"))).toBe(false);
  expect(calls()).toBe("");
});

test("the wrong commit, invalid APK checksum and unpinned image ID are rejected before upload", () => {
  const { run, inputs, file, calls } = fixture();
  inputs();
  const manifest = file("suite/build-manifest.json");
  const original = fs.readFileSync(manifest);
  fs.writeFileSync(manifest, "{}");
  expect(failure(run())).toContain("commit");
  fs.writeFileSync(manifest, original);
  const core = file("suite/" + HEADLESS_CORE_APK_NAME);
  fs.appendFileSync(core, "x");
  expect(failure(run())).toContain("SHA-256 mismatch");
  expect(calls()).toBe("");
  fs.writeFileSync(core, "ai.alphacompute.alphaphone");
  const published = file("published.json");
  const baseline = fs.readFileSync(published, "utf8");
  fs.writeFileSync(published, baseline.replace("1234", "4321"));
  expect(failure(run())).toContain("published version");
  expect(calls()).toBe("");
  fs.writeFileSync(published, baseline);
  expect(failure(run({ builderImageId: "999" }))).toContain("image ID");
  expect(calls()).not.toContain("storage cp");
  expect(calls()).not.toContain("instances create");
}, 60_000);

test.each([
  { target: "cuttlefish", missing: "lib/x86_64/libeliza_node.so" },
  { target: "pixel10a", missing: "lib/arm64-v8a/libparadeevoicejni.so" },
  { target: "cuttlefish", missing: "lib/x86_64/libelizainference.so" },
  { target: "pixel10a", missing: "lib/arm64-v8a/libc++_shared.so" },
] as const)("rejects $missing available only for the other ABI before touching GCP", ({ target, missing }) => {
  const { run, inputs, calls } = fixture(target);
  inputs(false, universalEntries.filter((entry) => entry !== missing));
  expect(failure(run())).toContain(missing);
  expect(calls()).toBe("");
}, 60_000);

test("refuses the ARM-only Pixel release APK for Cuttlefish before uploading inputs", () => {
  const { run, inputs, calls } = fixture("cuttlefish");
  inputs(false, runtimeEntries("arm64-v8a"));
  expect(failure(run())).toContain("lib/x86_64/libeliza_node.so");
  expect(calls()).toBe("");
}, 60_000);

test.each(["cuttlefish", "pixel10a"] as const)("binds %s provision, verified fetch and teardown to a single VM", (target) => {
  const { run, cwd, file, inputs, calls } = fixture(target);
  inputs();
  const provision = run();
  if (!provision.ok) throw new Error(provision.message);
  const { plan } = provision.data;
  expect(plan.gcloudPath).toBe(file("gcloud"));
  expect(calls()).toContain("--metadata-from-file=startup-script=" + plan.scriptPath);
  expect(calls()).toContain("--max-run-duration=11h");
  expect(calls()).toContain("--instance-termination-action=DELETE");
  expect(calls()).not.toContain("cloud-platform");
  expect(digest(file("inputs.tar.gz"))).toBe(plan.inputsSha256);
  execFileSync("bash", ["-n", plan.scriptPath]);
  const checkout = file("verified");
  fs.mkdirSync(checkout);
  execFileSync("tar", ["-xzf", file("inputs.tar.gz")], { cwd: checkout });
  fs.renameSync(path.join(checkout, "source"), path.join(checkout, ".git"));
  execFileSync("git", ["init", "-q", checkout]);
  execFileSync("git", ["checkout", "-q", "--detach", plan.sourceCommit], { cwd: checkout });
  expect(fs.existsSync(path.join(checkout, "apps/app/aosp/cuttlefish.json"))).toBe(true);
  expect(fs.existsSync(path.join(checkout, "apps/app/aosp/headless-runtime.json"))).toBe(true);
  expect(fs.existsSync(path.join(checkout, "gcloud"))).toBe(false);
  expect(fs.existsSync(path.join(checkout, "launcher.apk"))).toBe(target === "pixel10a");
  expect(fs.readdirSync(path.join(checkout, "suite")).filter((name) => name.endsWith(".apk"))).toHaveLength(22);
  expect(fs.readFileSync(plan.scriptPath, "utf8")).toContain(plan.sourceCommit);
  expect(run().ok).toBe(false);
  expect(calls().match(/instances create/g)).toHaveLength(1);

  fs.mkdirSync(file("artifacts"));
  const [image, host] = plan.artifacts;
  const manifest = plan.artifacts.at(-1)!;
  fs.writeFileSync(file("artifacts/" + image), "image");
  fs.writeFileSync(file("artifacts/" + host), "host");
  const evidence = {
    development: false,
    imageSha256: digest(file("artifacts/" + image)), hostSha256: digest(file("artifacts/" + host)),
    aospTag: plan.aospTag, lunch: plan.lunchTarget, owner: plan.owner, sourceCommit: plan.sourceCommit, inputsSha256: plan.inputsSha256,
  };
  fs.writeFileSync(file("artifacts/" + manifest), JSON.stringify(evidence));
  fs.writeFileSync(file("artifacts/" + image), "corrupted");
  expect(run({ action: "fetch" }).ok).toBe(false);
  const local = path.resolve(cwd, plan.commands.fetch.at(-1)!);
  expect(fs.existsSync(local)).toBe(false);
  fs.writeFileSync(file("artifacts/" + image), "image");
  expect(run({ action: "fetch" }).ok).toBe(true);
  expect(fs.readFileSync(path.join(local, image), "utf8")).toBe("image");

  fs.unlinkSync(file(".eliza/packages/os/aosp/aosp.lock.json"));
  const vm = fs.readFileSync(file("vm"), "utf8");
  for (const altered of [vm.replace("987", "988"), vm.replace(plan.owner, "foreign"), vm.replace(target, "other")]) {
    fs.writeFileSync(file("vm"), altered);
    expect(run({ action: "teardown" }).ok).toBe(false);
    expect(fs.existsSync(file("deleted"))).toBe(false);
  }
  fs.writeFileSync(file("vm"), vm);
  expect(run({ action: "teardown", zone: "us-west1-b" }).ok).toBe(false);
  expect(run({ action: "teardown" }).ok).toBe(true);
  expect(calls().match(/instances delete/g)).toHaveLength(1);
}, 60_000);

test("a debug Cuttlefish build admits only matching debug packages and a staged debug certificate", () => {
  const { run, inputs, file, calls } = fixture("cuttlefish");
  inputs(true);
  const dev = { development: true, machine: "n2-highmem-32", diskType: "pd-standard", launcherManifest: undefined, launcherApk: undefined };
  expect(run().ok).toBe(false);
  vi.stubEnv("FIXTURE_DEBUG", "");
  expect(failure(run(dev))).toContain("Wrong build type");
  expect(calls()).toBe("");
  vi.stubEnv("FIXTURE_DEBUG", "1");
  const result = run(dev);
  if (!result.ok) throw new Error(result.message);
  expect(result.data.plan.development).toBe(true);
  expect(calls()).toContain("--boot-disk-type=pd-standard");
  expect(calls()).toContain("--machine-type=n2-highmem-32");
  expect(result.data.plan.machine.vcpus).toBe(32);
  expect(fs.readFileSync(result.data.plan.scriptPath, "utf8")).toContain("DEVELOPMENT='true'");

  const service = "control-bridge/src/ai/alphacompute/control/AlphaControlBridgeService.java";
  const original = fs.readFileSync(path.join(root, "apps/app/aosp", service), "utf8");
  const stage = file("stage");
  fs.mkdirSync(path.dirname(path.join(stage, service)), { recursive: true });
  fs.writeFileSync(path.join(stage, service), original);
  const installer = "sandboxed-play/installer/src/ai/alphacompute/playinstaller/AlphaPlayInstallerService.java";
  const originalInstaller = fs.readFileSync(path.join(root, "apps/app/aosp", installer), "utf8");
  fs.mkdirSync(path.dirname(path.join(stage, installer)), { recursive: true });
  const nativeApps = PIXEL_NATIVE_SUITE_ENTRIES.map((entry) => ({
    applicationId: entry.applicationId, matchesCoreSigner: true, matchesReleaseSigner: false, certificateSha256: debugSigner,
  }));
  const stageReport = (target: string) => fs.writeFileSync(path.join(stage, "suite-stage-manifest.json"), JSON.stringify({
    target, abi: "x86_64", signerSha256: releaseSigner, launcher: { headlessCore: true }, nativeApps,
  }));
  stageReport("Pixel10a");
  expect(() => pinDevelopmentServiceSigner(stage)).toThrow("Cuttlefish");
  nativeApps[0].certificateSha256 = releaseSigner;
  stageReport("Cuttlefish");
  expect(() => pinDevelopmentServiceSigner(stage)).toThrow("development signer");
  expect(fs.readFileSync(path.join(stage, service), "utf8")).toBe(original);
  nativeApps[0].certificateSha256 = debugSigner;
  stageReport("Cuttlefish");
  fs.writeFileSync(path.join(stage, installer), "");
  expect(() => pinDevelopmentServiceSigner(stage)).toThrow("unique staged debug signer pin");
  expect(fs.readFileSync(path.join(stage, service), "utf8")).toBe(original);
  fs.writeFileSync(path.join(stage, installer), originalInstaller);
  pinDevelopmentServiceSigner(stage);
  expect(fs.readFileSync(path.join(stage, installer), "utf8"))
    .toBe(originalInstaller.replace(/(ALPHA_DEBUG_SIGNER_HEX\s*=\s*")[0-9a-f]{64}/, "$1" + debugSigner));
  const changed = fs.readFileSync(path.join(stage, service), "utf8");
  expect(changed).toBe(original.replace(/(ALPHA_DEBUG_SIGNER_HEX\s*=\s*")[0-9a-f]{64}/, "$1" + debugSigner));
}, 60_000);
