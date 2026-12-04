import fs from "node:fs";
import path from "node:path";
import {
  THEME_PACKS,
  evaluateThemeContrast,
  generateAospThemeRroFiles,
  renderThemePacksCss,
} from "@repo/design-system";
import { defineCommand } from "../runner.ts";

const AOSP_THEMES_DIR = "apps/app/aosp/themes";
const PACKS_CSS = "packages/design-system/themes/packs.css";

interface GeneratedThemeFile {
  readonly path: string;
  readonly content: string;
}

/** Structured output of `pnpm cli themes generate`. */
interface ThemesReport {
  readonly mode: "write" | "check";
  readonly files: number;
  readonly contrastFailures: readonly string[];
  readonly stale: readonly string[];
  readonly written: readonly string[];
}

function contrastFailures(): readonly string[] {
  return THEME_PACKS.flatMap((pack) =>
    evaluateThemeContrast(pack)
      .filter((check) => !check.pass)
      .map((check) => `${pack.id} ${check.pair}: ${String(check.ratio)} < ${String(check.minimum)}`),
  );
}

function generatedFiles(): readonly GeneratedThemeFile[] {
  return [
    ...generateAospThemeRroFiles(THEME_PACKS).map((file) => ({
      path: path.posix.join(AOSP_THEMES_DIR, file.relativePath),
      content: file.content,
    })),
    { path: PACKS_CSS, content: renderThemePacksCss(THEME_PACKS) },
  ];
}

function isStale(rootDir: string, file: GeneratedThemeFile): boolean {
  const target = path.join(rootDir, file.path);
  return !fs.existsSync(target) || fs.readFileSync(target, "utf8") !== file.content;
}

export const themesCommand = defineCommand({
  name: "themes",
  summary: "Generate the AOSP RRO theme packs and packs.css from the design-system theme catalog",
  usage: "pnpm cli themes generate [--check] [--json]",
  flags: {
    check: { kind: "boolean", description: "Report stale generated files without writing them" },
  },
  run: ({ flags, positionals }, ctx) => {
    if (positionals.length !== 1 || positionals[0] !== "generate") {
      return { ok: false, message: "Usage: pnpm cli themes generate [--check] [--json]", exitCode: 2 };
    }
    const mode = flags.check ? "check" : "write";
    const failures = contrastFailures();
    const files = generatedFiles();
    const stale = files.filter((file) => isStale(ctx.rootDir, file)).map((file) => file.path);
    const written = failures.length === 0 && mode === "write" ? stale : [];
    for (const file of files.filter((candidate) => written.includes(candidate.path))) {
      const target = path.join(ctx.rootDir, file.path);
      fs.mkdirSync(path.dirname(target), { recursive: true });
      fs.writeFileSync(target, file.content, "utf8");
    }
    const report: ThemesReport = { mode, files: files.length, contrastFailures: failures, stale, written };
    if (failures.length > 0) {
      return { ok: false, data: report, message: `WCAG contrast check failed:\n${failures.join("\n")}` };
    }
    if (mode === "check" && stale.length > 0) {
      return { ok: false, data: report, message: `Out-of-date generated theme files (${String(stale.length)}):\n${stale.join("\n")}` };
    }
    const summary = mode === "check"
      ? `${String(files.length)} generated theme files are up to date.`
      : `Generated ${String(files.length)} theme files (${String(written.length)} updated).`;
    return { ok: true, data: report, lines: [summary] };
  },
});
