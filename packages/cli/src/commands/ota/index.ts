import { defineCommand } from "../../runner.ts";
import { type ChannelKind, runVerifyChannel } from "./channel.ts";
import { runOtaDevice } from "./device.ts";
import { runOtaDoctor } from "./doctor.ts";
import { type E2eMode, runEmulatorE2e } from "./emulator.ts";

function parseChannelKind(value: string | undefined): ChannelKind | undefined {
  if (value === undefined || value === "all") return "all";
  if (value === "launcher" || value === "os") return value;
  return undefined;
}

function parseE2eMode(value: string | undefined): E2eMode | undefined {
  if (value === undefined || value === "all") return "all";
  if (value === "silent" || value === "background" || value === "prompt" || value === "negative") return value;
  return undefined;
}

/** Operational OTA verification commands: doctor, verify-channel, device, and emulator-e2e. */
export const otaCommand = defineCommand({
  name: "ota",
  summary: "Audit OTA config, verify live channels, say whether a connected phone can take them, and run emulator OTA E2E checks",
  usage: "pnpm cli ota <doctor|verify-channel|device|emulator-e2e> [options] [--json]",
  flags: {
    kind: {
      kind: "string",
      description: "Channel kind for verify-channel: launcher, os, or all (default: all)",
    },
    download: {
      kind: "boolean",
      description: "Stream full artifact and verify SHA-256 and byte length in verify-channel",
    },
    "manifest-url": {
      kind: "string",
      description: "Override manifest HTTPS URL for verify-channel",
    },
    "ca-cert": {
      kind: "string",
      description: "Optional PEM CA certificate path for local HTTPS verify-channel testing",
    },
    avd: {
      kind: "string",
      description: "Android emulator AVD name for emulator-e2e",
    },
    serial: {
      kind: "string",
      description: "Connected adb serial for device and emulator-e2e",
    },
    "v1-apk": {
      kind: "string",
      description: "Path to baseline v1 signed APK for emulator-e2e",
    },
    "v2-apk": {
      kind: "string",
      description: "Path to target v2 signed APK for emulator-e2e",
    },
    "skip-build": {
      kind: "boolean",
      description: "Skip APK build step in emulator-e2e",
    },
    mode: {
      kind: "string",
      description: "Emulator E2E scenario mode: silent, background, prompt (background cache, then Android's own ending in front), negative, or all (default: all)",
    },
  },
  run: async ({ flags, positionals }, ctx) => {
    const [subcommand] = positionals;
    switch (subcommand) {
      case "doctor": {
        const report = runOtaDoctor(ctx.rootDir);
        const lines = report.checks.map((check) =>
          `[${check.status.toUpperCase()}] ${check.id}: ${check.summary}${check.detail ? ` (${check.detail})` : ""}`,
        );
        if (!report.ok) {
          return {
            ok: false,
            message: `OTA doctor found ${report.failed} failing check(s).`,
            data: report,
          };
        }
        return { ok: true, data: report, lines };
      }
      case "verify-channel": {
        const kind = parseChannelKind(flags.kind);
        if (!kind) {
          return { ok: false, message: `Invalid --kind "${String(flags.kind)}". Expected launcher, os, or all.`, exitCode: 2 };
        }
        if (kind === "all" && flags["manifest-url"] !== undefined) {
          return { ok: false, message: "--manifest-url requires --kind launcher or --kind os, not --kind all.", exitCode: 2 };
        }
        const result = await runVerifyChannel({
          rootDir: ctx.rootDir,
          kind,
          manifestUrlOverride: flags["manifest-url"],
          download: flags.download,
          caCertPath: flags["ca-cert"],
        });
        const lines = result.reports.map((report) =>
          `[${report.ok ? "PASS" : "FAIL"}] ${report.kind} ${report.manifestUrl} version=${String(report.version)} redirects=${report.manifestRedirects}/${String(report.artifactRedirects)}${report.errors.length > 0 ? ` errors=${report.errors.join("; ")}` : ""}`,
        );
        if (!result.ok) {
          return {
            ok: false,
            message: "One or more OTA channel checks failed.",
            data: result,
          };
        }
        return { ok: true, data: result, lines };
      }
      case "device": {
        const report = await runOtaDevice({ rootDir: ctx.rootDir, serial: flags.serial });
        const variant = report.launcher.installed.variant;
        const lines = [
          `[${report.launcher.standing.toUpperCase()}] ${variant === "unknown" ? "app" : variant}: ${report.launcher.summary}`,
          `[${report.os.standing.toUpperCase()}] os: ${report.os.summary}`,
        ];
        if (!report.ok) {
          return { ok: false, message: `${report.serial} cannot take what the update channels serve.\n${lines.join("\n")}`, data: report };
        }
        return { ok: true, data: report, lines };
      }
      case "emulator-e2e": {
        const mode = parseE2eMode(flags.mode);
        if (!mode) {
          return { ok: false, message: `Invalid --mode "${String(flags.mode)}". Expected silent, background, prompt, negative, or all.`, exitCode: 2 };
        }
        const report = await runEmulatorE2e({
          rootDir: ctx.rootDir,
          avd: flags.avd,
          serial: flags.serial,
          v1Apk: flags["v1-apk"],
          v2Apk: flags["v2-apk"],
          skipBuild: flags["skip-build"],
          mode,
        });
        const lines = report.scenarios.map((item) => `[${item.ok ? "PASS" : "FAIL"}] ${item.scenario}: ${item.detail}`);
        if (!report.ok) {
          return { ok: false, message: "One or more emulator OTA E2E scenarios failed.", data: report };
        }
        return { ok: true, data: report, lines };
      }
      default:
        return {
          ok: false,
          message: `Unknown ota subcommand "${subcommand ?? ""}". Use doctor, verify-channel, device, or emulator-e2e.`,
          exitCode: 2,
        };
    }
  },
});
