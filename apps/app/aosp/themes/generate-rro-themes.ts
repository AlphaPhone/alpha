#!/usr/bin/env node
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import {
  THEME_PACKS,
  evaluateThemeContrast,
  generateAospThemeRroFiles,
  renderThemePacksCss,
} from "../../../../packages/design-system/themes/index.ts";

const scriptDir = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(scriptDir, "../../../..");
const packsCssPath = path.join(repoRoot, "packages/design-system/themes/packs.css");

function verifyAllContrast(): void {
  const failures: string[] = [];
  for (const pack of THEME_PACKS) {
    for (const check of evaluateThemeContrast(pack)) {
      if (!check.pass) {
        failures.push(`${pack.id} ${check.pair}: ${String(check.ratio)} < ${String(check.minimum)}`);
      }
    }
  }
  if (failures.length > 0) {
    throw new Error(`WCAG contrast check failed:\n${failures.join("\n")}`);
  }
}

function main(): void {
  const args = new Set(process.argv.slice(2));
  const checkOnly = args.has("--check");
  verifyAllContrast();

  const generatedFiles = [
    ...generateAospThemeRroFiles(THEME_PACKS).map((file) => ({
      absPath: path.join(scriptDir, file.relativePath),
      displayPath: path.posix.join("apps/app/aosp/themes", file.relativePath),
      content: file.content,
    })),
    {
      absPath: packsCssPath,
      displayPath: "packages/design-system/themes/packs.css",
      content: renderThemePacksCss(THEME_PACKS),
    },
  ];

  const drift: string[] = [];
  let written = 0;

  for (const entry of generatedFiles) {
    const existing = existsSync(entry.absPath) ? readFileSync(entry.absPath, "utf8") : undefined;
    if (existing === entry.content) continue;
    if (checkOnly) {
      drift.push(entry.displayPath);
      continue;
    }
    mkdirSync(path.dirname(entry.absPath), { recursive: true });
    writeFileSync(entry.absPath, entry.content, "utf8");
    written += 1;
  }

  if (checkOnly) {
    if (drift.length > 0) {
      process.stderr.write(`Out-of-date generated theme files (${String(drift.length)}):\n${drift.join("\n")}\n`);
      process.exitCode = 1;
      return;
    }
    process.stdout.write(`OK: ${String(generatedFiles.length)} generated AOSP RRO & CSS theme files are up to date.\n`);
    return;
  }

  process.stdout.write(`Generated ${String(generatedFiles.length)} theme files (${String(written)} updated).\n`);
}

main();
