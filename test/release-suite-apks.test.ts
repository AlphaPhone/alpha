import { spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { isMap, isSeq, parseDocument } from "yaml";

const workflow = parseDocument(readFileSync(join(import.meta.dirname, "../.github/workflows/release-suite-apks.yml"), "utf8"));
const resolved = "${{ steps.validate.outputs.resolved_version }}";

function step(name: string, document = workflow, job = "build") {
  const steps = document.getIn(["jobs", job, "steps"]);
  if (!isSeq(steps)) throw new Error("Missing build steps");
  const found = steps.items.find((row) => isMap(row) && row.get("name") === name);
  if (!isMap(found)) throw new Error(`Missing step ${name}`);
  return found;
}

function runStep(name: string, cwd: string, env: Record<string, string>) {
  const script = step(name).get("run");
  if (typeof script !== "string") throw new Error(`Missing script for ${name}`);
  return spawnSync("bash", ["-c", script], { cwd, env: { PATH: process.env.PATH, ...env }, encoding: "utf8" });
}

describe('Suite version codes (spec/app/image/index.md, "The native Pixel build keeps each admitted app intact through signing")', () => {
  it("keeps one public launcher and OS publication and limits native builds to internal artifacts", () => {
    const scripts = join(import.meta.dirname, "../scripts/ci");
    const result = spawnSync("python3", ["-m", "unittest", "test_native_update"], { cwd: scripts, encoding: "utf8" });
    expect(result.status, result.stdout + result.stderr).toBe(0);
    const release = parseDocument(readFileSync(join(import.meta.dirname, "../.github/workflows/release.yml"), "utf8"));
    const queue = step("Admit the exact published launcher before the next channel change", release, "queue-pixel");
    expect(queue.get("run")).toBe("python3 scripts/ci/app_update_producer.py launcher-queue-pixel");
    expect(queue.getIn(["env", "NATIVE_SUITE_RUN"])).toBeUndefined();
    expect(queue.getIn(["env", "NATIVE_SUITE_ATTEMPT"])).toBeUndefined();
    const dependencies = release.getIn(["jobs", "queue-pixel", "needs"]);
    if (!isSeq(dependencies)) throw new Error("Missing release dependencies");
    expect(dependencies.toJSON()).toEqual(["publish", "reconcile"]);
    expect(release.hasIn(["jobs", "queue-native"])).toBe(false);
    expect(workflow.hasIn(["jobs", "publish"])).toBe(false);
    const pixel = parseDocument(readFileSync(join(import.meta.dirname, "../.github/workflows/release-pixel.yml"), "utf8"));
    const gate = step("Require the original Alpha launcher for customer OTA", pixel, "admit");
    expect(gate.get("if")).toBe("inputs.native_ui && inputs.purpose != 'qualification'");
    expect(gate.get("run")).toContain("exit 1");
  });

  it("uses one resolved version for all three builds and records the original request separately", () => {
    for (const name of ["Build unsigned pure-native release APKs", "Build and verify unsigned Headless Core release APK", "Build unsigned Capacitor suite release APKs"]) {
      for (const key of ["ALPHA_VERSION_CODE", "ELIZAOS_VERSION_CODE"]) expect(step(name).getIn(["env", key])).toBe(resolved);
    }
    const stage = step("Stage unsigned APKs and write checksums");
    expect(stage.getIn(["env", "VERSION_CODE"])).toBe("${{ inputs.version_code }}");
    expect(stage.getIn(["env", "RESOLVED_VERSION"])).toBe(resolved);
    expect(step("Verify unsigned suite APK versions").getIn(["env", "RESOLVED_VERSION"])).toBe(resolved);
  });

  it("signs the APKs of the attempt that built them when only the sign job runs again", () => {
    const artifactName = (job: string, action: string) => {
      const steps = workflow.getIn(["jobs", job, "steps"]);
      if (!isSeq(steps)) throw new Error(`Missing ${job} steps`);
      const found = steps.items.find((row) => isMap(row) && String(row.get("uses")).startsWith(`actions/${action}-artifact@`));
      return isMap(found) ? found.getIn(["with", "name"]) : undefined;
    };
    const inAttempt = (value: unknown, attempt: string) => String(value).replace("${{ github.run_attempt }}", attempt);
    const built = inAttempt(workflow.getIn(["jobs", "build", "outputs", "artifact-attempt"]), "1");
    expect(inAttempt(artifactName("sign", "download"), "2").replace("${{ needs.build.outputs.artifact-attempt }}", built))
      .toBe(inAttempt(artifactName("build", "upload"), "1"));
  });

  it("rejects a retained signed suite with inconsistent versions before Pixel publication", () => {
    const pixel = parseDocument(readFileSync(join(import.meta.dirname, "../.github/workflows/release-pixel.yml"), "utf8"));
    const admission = step("Verify signed suite versions before production", pixel, "admit");
    expect(admission.get("if")).toBe("inputs.native_ui && inputs.purpose != 'qualification'");
    const script = admission.get("run");
    if (typeof script !== "string") throw new Error("Missing signed suite guard");
    const cwd = mkdtempSync(join(tmpdir(), "pixel-signed-suite-"));
    try {
      const tools = join(cwd, "build-tools/36.0.0");
      const apks = join(cwd, "suite-apks");
      mkdirSync(tools, { recursive: true });
      mkdirSync(apks);
      writeFileSync(join(tools, "aapt2"), '#!/bin/sh\n[ "$1 $2" = "dump badging" ] && cat "$3"\n', { mode: 0o755 });
      const badge = (file: string, code: string) =>
        writeFileSync(join(apks, file), `package: name='example.app' versionCode='${code}' versionName='1.0'\n`);
      const verify = (requestedVersionCode = "", resolvedVersion = "314", apkCount = 22) => {
        writeFileSync(join(apks, "build-manifest.json"), JSON.stringify({ requestedVersionCode, resolvedVersion, apkCount }));
        return spawnSync("bash", ["-c", script], { cwd, env: { PATH: process.env.PATH, RUNNER_TEMP: cwd, ANDROID_HOME: cwd } }).status;
      };
      const core = "alpha-core-headless-release.apk";
      badge(core, "314");
      for (let i = 1; i <= 21; i++) badge(`native-${i}.apk`, "314");
      expect(verify()).toBe(0);
      expect(verify("314")).toBe(0);
      expect(verify("315")).toBe(1);
      expect(verify("", "")).toBe(1);
      expect(verify("", "314", 23)).toBe(1);
      expect(verify("", "0314")).toBe(1);
      expect(verify("", "2100000001")).toBe(1);
      badge(core, "121");
      expect(verify()).toBe(1);
      badge(core, "314");
      badge("native-21.apk", "1");
      expect(verify()).toBe(1);
      writeFileSync(join(apks, "native-21.apk"), "unreadable");
      expect(verify()).toBe(1);
      rmSync(join(apks, "native-21.apk"));
      expect(verify("", "314", 21)).toBe(1);
    } finally {
      rmSync(cwd, { recursive: true, force: true });
    }
  });

  it.each([["", "314"], ["667", "667"]])("checks every APK against the actual dispatch result for input '%s'", (input, expected) => {
    const cwd = mkdtempSync(join(tmpdir(), "suite-version-"));
    try {
      const output = join(cwd, "output");
      const dispatch = (code: string, run: string) => runStep("Validate dispatch inputs", cwd, {
        GITHUB_OUTPUT: output, INCLUDE_HEADLESS_CORE: "true", VERSION_CODE: code, RUN_NUMBER: run,
      });
      expect(dispatch(input, "314").status).toBe(0);
      const version = readFileSync(output, "utf8").match(/^resolved_version=(.+)$/m)?.[1];
      expect(version).toBe(expected);
      const tools = join(cwd, "build-tools/36.0.0");
      const apks = join(cwd, "unsigned-apks");
      mkdirSync(tools, { recursive: true });
      mkdirSync(apks);
      writeFileSync(join(tools, "aapt2"), '#!/bin/sh\n[ "$1 $2" = "dump badging" ] && cat "$3"\n', { mode: 0o755 });
      const verify = () => runStep("Verify unsigned suite APK versions", cwd, { ANDROID_HOME: cwd, RUNNER_TEMP: cwd, RESOLVED_VERSION: expected });
      const badge = (name: string, code: string) => writeFileSync(join(apks, name), `package: name='example.app' versionCode='${code}' versionName='1.0'\n`);
      badge("native.apk", expected);
      badge("suite.apk", expected);
      badge("core.apk", expected);
      expect(verify().status).toBe(0);
      badge("suite.apk", "707");
      expect(verify().status).toBe(1);
      badge("suite.apk", "");
      expect(verify().status).toBe(1);
      expect(dispatch("18446744073709551617", "314").status).toBe(1);
      expect(dispatch("", "2100000001").status).toBe(1);
    } finally {
      rmSync(cwd, { recursive: true, force: true });
    }
  });
});
