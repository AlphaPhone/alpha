import { execFileSync } from "node:child_process";
import { existsSync, lstatSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { gzipSync } from "node:zlib";

const UNSAFE_ZIP_ENTRY = /[*?[\]\\]|\0/;

/** The Android SDK build tool `name` of build-tools 36.0.0 under `env.ANDROID_HOME`. */
export function buildTool(name: string, env: NodeJS.ProcessEnv): string {
  const tool = join(env.ANDROID_HOME ?? "", "build-tools/36.0.0", name);
  if (!existsSync(tool)) throw new Error(`Missing ${name}: install Android SDK build-tools;36.0.0`);
  return tool;
}

/** Throws unless `entry` is a plain relative path inside an archive, with no glob character, NUL or `..`. */
export function assertSafeZipEntry(entry: string): void {
  if (entry === "" || entry.startsWith("/") || UNSAFE_ZIP_ENTRY.test(entry) || entry.split("/").some((part) => part === "" || part === "." || part === "..")) {
    throw new Error(`Refusing unsafe archive entry path: ${entry}`);
  }
}

/** Whether the APK's Cordova `config.xml` sets `DisableDeploy`, which stops Capacitor serving a page path a page persisted. */
export function deployDisabled(file: string, env: NodeJS.ProcessEnv): boolean {
  const aapt = buildTool("aapt", env);
  const table = execFileSync(aapt, ["dump", "--values", "resources", file], { encoding: "utf8", maxBuffer: 256 * 1024 * 1024 });
  const entry = /:xml\/config: t=0x03[^\n]*\n\s*\(string8\) "([^"]+)"/.exec(table)?.[1];
  if (entry === undefined) return false;
  assertSafeZipEntry(entry);
  const xml = execFileSync(aapt, ["dump", "xmltree", file, entry], { encoding: "utf8" });
  const [preference, duplicate] = xml.split(/^[ \t]*E: /m).filter((element) =>
    /^:?preference(?:[ \t]|$)/.test(element) && /^[ \t]*A: name="DisableDeploy"(?: \(Raw: "DisableDeploy"\))?$/im.test(element),
  );
  return preference !== undefined && duplicate === undefined
    && /^[ \t]*A: value=(?:"true"|\(type 0x12\)0xffffffff)(?: \(Raw: "true"\))?$/m.test(preference);
}

/**
 * The Android Gradle plugin's asset merge gunzips every asset named `*.gz` once and drops the extension.
 * Wrapping staged `*.gz` page assets (such as `public/ocr/eng.traineddata.gz`) in one extra gzip layer as
 * `<name>.gz` lets AGP unwrap them back to the exact bytes and filename.
 */
export function keepGzipAssets(assets: string): void {
  if (!existsSync(assets)) return;
  for (const name of readdirSync(assets, { recursive: true }).map(String)) {
    const file = join(assets, name);
    if (!name.endsWith(".gz") || name.endsWith(".gz.gz") || !lstatSync(file).isFile()) continue;
    writeFileSync(`${file}.gz`, gzipSync(readFileSync(file)));
    rmSync(file);
  }
}
