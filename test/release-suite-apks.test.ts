import { spawnSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { isMap, isSeq, parseDocument } from "yaml";

const workflow = parseDocument(readFileSync(join(import.meta.dirname, "../.github/workflows/release-suite-apks.yml"), "utf8"));
const resolved = "${{ steps.validate.outputs.resolved_version }}";

function step(name: string) {
  const steps = workflow.getIn(["jobs", "build", "steps"]);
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
  it("uses one resolved version for all three builds and records the original request separately", () => {
    for (const name of ["Build unsigned pure-native release APKs", "Build and verify unsigned Headless Core release APK", "Build unsigned thin-suite release APKs"]) {
      for (const key of ["ALPHA_VERSION_CODE", "ELIZAOS_VERSION_CODE"]) expect(step(name).getIn(["env", key])).toBe(resolved);
    }
    const stage = step("Stage unsigned APKs and write checksums");
    expect(stage.getIn(["env", "VERSION_CODE"])).toBe("${{ inputs.version_code }}");
    expect(stage.getIn(["env", "RESOLVED_VERSION"])).toBe(resolved);
    expect(step("Verify unsigned suite APK versions").getIn(["env", "RESOLVED_VERSION"])).toBe(resolved);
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
      badge("thin.apk", expected);
      badge("core.apk", expected);
      expect(verify().status).toBe(0);
      badge("thin.apk", "707");
      expect(verify().status).toBe(1);
      badge("thin.apk", "");
      expect(verify().status).toBe(1);
      expect(dispatch("18446744073709551617", "314").status).toBe(1);
      expect(dispatch("", "2100000001").status).toBe(1);
    } finally {
      rmSync(cwd, { recursive: true, force: true });
    }
  });
});
