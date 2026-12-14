import { defineCommand, type CliContext, type CommandResult } from "../runner.ts";
import { runEmulatorE2e } from "./alpha-next-emulator.ts";
import { runOverlayLab } from "./alpha-next-overlay-lab.ts";
import {
  isGcpAospAction,
  isGcpAospTarget,
  runGcpAosp,
  type GcpAospAction,
  type GcpAospTarget,
} from "./alpha-next-gcp-aosp.ts";
import { runPixelDeploy } from "./alpha-next-pixel-deploy-exec.ts";
import { runSyncFonts, runSyncTokens } from "./alpha-next-tokens.ts";
import { runManifest, runValidate } from "./alpha-next-validate.ts";
import { isWalkthroughAction, runWalkthrough, type WalkthroughAction } from "./alpha-next-walkthrough.ts";

/** Validated subcommands supported under `pnpm cli alpha-next`. */
export type AlphaNextSubcommand =
  | "sync-tokens"
  | "sync-fonts"
  | "manifest"
  | "validate"
  | "emulator-e2e"
  | "walkthrough"
  | "gcp-aosp"
  | "pixel-deploy";

interface AlphaNextFlags {
  readonly check: boolean;
  readonly write: boolean;
  readonly "with-fonts": boolean;
  readonly aapt2: boolean;
  readonly "dry-run": boolean;
  readonly "overlay-lab": boolean;
  readonly spot: boolean;
  readonly execute: boolean;
  readonly target: string | undefined;
  readonly out: string | undefined;
  readonly url: string | undefined;
  readonly tokens: string | undefined;
  readonly suite: string | undefined;
  readonly "apk-dir": string | undefined;
  readonly "models-dir": string | undefined;
  readonly avd: string | undefined;
  readonly serial: string | undefined;
  readonly timeout: string | undefined;
  readonly project: string | undefined;
  readonly zone: string | undefined;
  readonly "native-plan": boolean;
  readonly "disk-type": string | undefined;
  readonly machine: string | undefined;
  readonly bucket: string | undefined;
  readonly instance: string | undefined;
  readonly "builder-image": string | undefined;
  readonly "builder-image-id": string | undefined;
  readonly "service-account": string | undefined;
  readonly "launcher-apk": string | undefined;
  readonly "launcher-manifest": string | undefined;
  readonly development: boolean;
  readonly receipt: string | undefined;
}

interface SubcommandSlot {
  readonly name: AlphaNextSubcommand;
  readonly summary: string;
  readonly run: (
    flags: AlphaNextFlags,
    positionals: readonly string[],
    ctx: CliContext,
  ) => CommandResult | Promise<CommandResult>;
}

const SUBCOMMANDS: Readonly<Record<AlphaNextSubcommand, SubcommandSlot>> = {
  "sync-tokens": {
    name: "sync-tokens",
    summary: "Generate or check Android colors/dimens XML from packages/design-system/tokens.json",
    run: (flags, _positionals, ctx) => runSyncTokens({
      check: flags.check,
      write: flags.write,
      withFonts: flags["with-fonts"],
      target: flags.target,
      out: flags.out,
      tokens: flags.tokens,
    }, ctx),
  },
  "sync-fonts": {
    name: "sync-fonts",
    summary: "Derive Android .ttf fonts and alpha_fonts.xml for Launcher3 without mutating packages/design-system/fonts/",
    run: (flags, _positionals, ctx) => runSyncFonts({
      check: flags.check,
      write: flags.write,
      out: flags.out,
    }, ctx),
  },
  manifest: {
    name: "manifest",
    summary: "Validate the Alpha NEXT suite app registry (apps/app/android/suite/apps.json)",
    run: (flags, _positionals, ctx) => runManifest({
      check: flags.check,
      suite: flags.suite,
    }, ctx),
  },
  validate: {
    name: "validate",
    summary: "Verify Alpha NEXT token sync, suite manifest, artifacts, security invariants, and optional aapt2 compile",
    run: (flags, _positionals, ctx) => runValidate({
      check: flags.check,
      aapt2: flags.aapt2,
      suite: flags.suite,
      tokens: flags.tokens,
      out: flags.out,
    }, ctx),
  },
  "emulator-e2e": {
    name: "emulator-e2e",
    summary: "Run or plan Tier-1 headless Android emulator end-to-end verification",
    run: (flags, _positionals, ctx) => flags["overlay-lab"]
      ? runOverlayLab({ dryRun: flags["dry-run"], serial: flags.serial, avd: flags.avd, target: flags.target })
      : runEmulatorE2e({
          dryRun: flags["dry-run"],
          apkDir: flags["apk-dir"],
          avd: flags.avd,
          serial: flags.serial,
          timeout: flags.timeout,
        }, ctx),
  },
  walkthrough: {
    name: "walkthrough",
    summary: "Capture all 18 views & Android emulator footage and render the 1080p Alpha NEXT walkthrough video",
    run: (flags, positionals, ctx) => {
      const rawAction = positionals[1] ?? "all";
      if (!isWalkthroughAction(rawAction)) {
        return {
          ok: false,
          message: `Unknown walkthrough action "${rawAction}". Expected: capture-web, capture-android, render, or all.`,
          exitCode: 2,
        };
      }
      const action: WalkthroughAction = rawAction;
      return runWalkthrough({
        action,
        dryRun: flags["dry-run"],
        out: flags.out,
        url: flags.url,
        apkDir: flags["apk-dir"],
        avd: flags.avd,
        serial: flags.serial,
        timeout: flags.timeout,
      }, ctx);
    },
  },
  "gcp-aosp": {
    name: "gcp-aosp",
    summary: "Find the enrolled Pixel release workflow, preview native inputs or tear down an owned GCP AOSP VM",
    run: (flags, positionals, ctx) => {
      const rawAction = positionals[1] ?? "plan";
      if (!isGcpAospAction(rawAction)) {
        return {
          ok: false,
          message: `Unknown gcp-aosp action "${rawAction}". Expected: plan, bootstrap-script, provision, fetch, or teardown.`,
          exitCode: 2,
        };
      }
      let target: GcpAospTarget | undefined;
      if (flags.target !== undefined) {
        if (!isGcpAospTarget(flags.target)) {
          return {
            ok: false,
            message: `Unknown gcp-aosp target "${flags.target}". Expected: pixel10a or cuttlefish.`,
            exitCode: 2,
          };
        }
        target = flags.target;
      }
      const action: GcpAospAction = rawAction;
      return runGcpAosp({
        action,
        target,
        project: flags.project,
        zone: flags.zone,
        machine: flags.machine,
        nativePlan: flags["native-plan"],
        diskType: flags["disk-type"],
        bucket: flags.bucket,
        instance: flags.instance,
        builderImage: flags["builder-image"],
        builderImageId: flags["builder-image-id"],
        serviceAccount: flags["service-account"],
        launcherApk: flags["launcher-apk"],
        launcherManifest: flags["launcher-manifest"],
        development: flags.development,
        apkDir: flags["apk-dir"],
        receipt: flags.receipt,
        spot: flags.spot,
        dryRun: flags["dry-run"],
      }, ctx);
    },
  },
  "pixel-deploy": {
    name: "pixel-deploy",
    summary: "Read-only preflight or reversible all-local deployment of Alpha NEXT + Gemma 4 models onto a userdebug Pixel 10a",
    run: (flags, _positionals, ctx) => runPixelDeploy({
      serial: flags.serial,
      apkDir: flags["apk-dir"],
      modelsDir: flags["models-dir"],
      out: flags.out,
      dryRun: flags["dry-run"],
      execute: flags.execute,
    }, ctx),
  },
};

function isAlphaNextSubcommand(value: string): value is AlphaNextSubcommand {
  return Object.hasOwn(SUBCOMMANDS, value);
}

/** Project CLI command group for Alpha NEXT generators and verification levers. */
export const alphaNextCommand = defineCommand({
  name: "alpha-next",
  summary: "Alpha NEXT Android token/font sync, manifest, validation, emulator, walkthrough, GCP AOSP, and Pixel deploy levers",
  usage: "pnpm cli alpha-next <sync-tokens|sync-fonts|manifest|validate|emulator-e2e|walkthrough|gcp-aosp|pixel-deploy> [options]",
  flags: {
    check: {
      kind: "boolean",
      description: "Verify generated resources or validation gates without writing",
    },
    write: {
      kind: "boolean",
      description: "Write generated Android resources or fonts to target directories",
    },
    "with-fonts": {
      kind: "boolean",
      description: "Also derive Launcher3 .ttf fonts and alpha_fonts.xml during sync-tokens",
    },
    aapt2: {
      kind: "boolean",
      description: "Run Android SDK aapt2 compile on Launcher3 overlay resources during validate",
    },
    "overlay-lab": {
      kind: "boolean",
      description: "Exercise Back, See screen and voice on the disposable debug AVD specified by --avd and --serial. Use --target all for every native app and three Android hosts.",
    },
    "dry-run": {
      kind: "boolean",
      description: "Inspect toolchain and plan without booting an AVD, provisioning cloud VMs, or mutating devices",
    },
    spot: {
      kind: "boolean",
      description: "Show the spot estimate for the legacy GCP build VM",
    },
    execute: {
      kind: "boolean",
      description: "Explicit opt-in required before pixel-deploy performs any mutating device action",
    },
    target: {
      kind: "string",
      short: "t",
      description: "Target scope: all|launcher3|ipc (sync-tokens) or pixel10a|cuttlefish (gcp-aosp)",
    },
    out: {
      kind: "string",
      short: "o",
      description: "Override output path for generated resources or walkthrough artifacts",
    },
    url: {
      kind: "string",
      description: "Existing Alpha app URL for walkthrough capture-web (skips launching Vite)",
    },
    tokens: {
      kind: "string",
      description: "Override path to design-system tokens.json",
    },
    suite: {
      kind: "string",
      description: "Override path to Android suite apps.json registry",
    },
    "apk-dir": {
      kind: "string",
      description: "Built APKs for emulator-e2e, walkthrough or pixel-deploy, or signed suite-apks directory for gcp-aosp",
    },
    "models-dir": {
      kind: "string",
      description: "Host cache directory containing downloaded local GGUF models for pixel-deploy",
    },
    avd: {
      kind: "string",
      description: "Android Virtual Device name for emulator-e2e or walkthrough (default: alpha_next_api35)",
    },
    serial: {
      kind: "string",
      description: "Target ADB device serial for emulator-e2e, walkthrough, or pixel-deploy. Pixel dry-runs inspect hardware only with an explicit serial.",
    },
    timeout: {
      kind: "string",
      description: "Boot timeout in seconds for emulator-e2e or walkthrough (default: 180)",
    },
    project: {
      kind: "string",
      description: "GCP project of the legacy AOSP VM",
    },
    zone: {
      kind: "string",
      description: "GCP compute zone for gcp-aosp, required for live teardown",
    },
    "native-plan": {
      kind: "boolean",
      description: "Preview native sizing and pins with gcp-aosp plan. Add --apk-dir for local package verification only",
    },
    "disk-type": {
      kind: "string",
      description: "GCP builder disk type (pd-ssd by default, pd-standard available for N2)",
    },
    machine: {
      kind: "string",
      description: "GCP machine type for gcp-aosp (native plan default: n2-highmem-64, smaller: n2-highmem-32)",
    },
    instance: {
      kind: "string",
      description: "Name of a prior native builder, required with --project and --zone for teardown",
    },
    "builder-image": {
      kind: "string",
      description: "Full HTTPS image URL of the prepared alpha-pixel-builder from pixel-host",
    },
    "builder-image-id": {
      kind: "string",
      description: "Pinned numeric image ID returned by pixel-host",
    },
    "service-account": {
      kind: "string",
      description: "Dedicated gcp-aosp build service account with access to the private input and output prefix",
    },
    development: {
      kind: "boolean",
      description: "Cuttlefish userdebug only. Supply a flat --apk-dir with app-core-debug.apk and 21 matching Gradle debug APKs",
    },
    "launcher-manifest": {
      kind: "string",
      description: "Previously published alpha-update-stable.json matching the signed --launcher-apk (Pixel only)",
    },
    "launcher-apk": {
      kind: "string",
      description: "Signed base launcher APK for Pixel product composition before Headless Core replacement",
    },
    receipt: {
      kind: "string",
      description: "Prior native build ownership receipt required for live teardown (default: INSTANCE.alpha-next.json)",
    },
    bucket: {
      kind: "string",
      description: "Legacy GCS bucket to show in the VM plan",
    },
  },
  run: ({ flags, positionals }, ctx) => {
    const subcommand = positionals[0];
    const available = Object.keys(SUBCOMMANDS).join(", ");
    if (!subcommand) {
      return {
        ok: false,
        message: `Missing alpha-next subcommand. Available: ${available}.`,
        exitCode: 2,
      };
    }
    if (!isAlphaNextSubcommand(subcommand)) {
      return {
        ok: false,
        message: `Unknown alpha-next subcommand "${subcommand}". Available: ${available}.`,
        exitCode: 2,
      };
    }
    return SUBCOMMANDS[subcommand].run(flags, positionals, ctx);
  },
});
