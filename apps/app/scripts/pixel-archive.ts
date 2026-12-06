import { execFileSync } from "node:child_process";
import { lstatSync, readFileSync } from "node:fs";
import { basename } from "node:path";
import { openPromise } from "yauzl";

const firmwareFile = "alpha-stallion-stock-firmware.avbmeta";
const firmwareSource = `vendor/alphaphone/brand/image-features/verified-boot/${firmwareFile}`;
const firmwareMember = `RADIO/${firmwareFile}`;
const firmwareFlag = "--include_descriptors_from_image";

/** Admits host metadata as regular files and preserves leaf links in Android filesystem payloads. */
export async function admitPixelArchiveLayout(zip: string, names: readonly string[], misc: Readonly<Record<string, string>>, purpose: "full" | "preserving") {
  const members = names.filter((name) => basename(name) === firmwareFile);
  const references = Object.entries(misc).filter(([field, value]) => field.endsWith("_args") && value.replace(/["'\\]/g, "").includes(firmwareFlag));
  if (members.length || references.length) {
    const root = references[0];
    if (members.length !== 1 || members[0] !== firmwareMember || references.length !== 1 || root?.[0] !== "avb_vbmeta_args"
      || !admittedPixelToolArguments(root[0], root[1]) || !root[1].split(/\s+/).includes(firmwareFlag)) {
      throw new Error("the Pixel firmware descriptors must come from the enrolled RADIO file in the top-level vbmeta arguments");
    }
    if (names.includes("META/fastboot-info.txt")) {
      const fastboot = execFileSync("unzip", ["-p", "-UU", zip, "META/fastboot-info.txt"], { encoding: "utf8", maxBuffer: 1 << 20 });
      if (fastboot.split(/\r?\n/).some((line) => line.split("#")[0]?.includes(firmwareFile))) throw new Error("the Pixel firmware descriptor file must not be flashed");
    }
    const enrolled = readFileSync(new URL(`../aosp/signing/stallion/${firmwareFile}`, import.meta.url));
    const local = lstatSync(firmwareSource, { throwIfNoEntry: false });
    const bytes = execFileSync("unzip", ["-p", "-UU", zip, firmwareMember], { maxBuffer: enrolled.length, stdio: ["ignore", "pipe", "pipe"] });
    if (!bytes.equals(enrolled) || (local && (!local.isFile() || local.size !== enrolled.length || !readFileSync(firmwareSource).equals(enrolled)))) {
      throw new Error("the Pixel firmware descriptors differ from the enrolled Google stock descriptors");
    }
  } else if (purpose === "preserving") {
    return;
  }
  const archive = await openPromise(zip, { autoClose: false, decodeStrings: false });
  const files = new Set<string>();
  const parents = new Set<string>();
  const seen = new Set<string>();
  const payload = /^(?:(?:SYSTEM|SYSTEM_EXT|PRODUCT|VENDOR|ODM|ROOT|SYSTEM_DLKM|VENDOR_DLKM|ODM_DLKM)\/|(?:BOOT|INIT_BOOT|RECOVERY|VENDOR_BOOT)\/RAMDISK\/).+/;
  let index = 0;
  try {
    for await (const entry of archive.eachEntry()) {
      const name = entry.fileNameRaw.toString("latin1");
      if (name !== names[index++] || entry.isEncrypted()) throw new Error("the Pixel archive directory differs from the admitted member names or is encrypted");
      const key = name.replace(/\/$/, "");
      const directory = name.endsWith("/");
      const kind = (entry.externalFileAttributes >>> 16) & 0o170000;
      if (seen.has(key) || (directory ? kind !== 0 && kind !== 0o040000 : kind !== 0 && kind !== 0o100000 && kind !== 0o120000)) {
        throw new Error("the Pixel archive has an ambiguous or unsupported filesystem entry");
      }
      if (kind === 0o120000 && !payload.test(name)) throw new Error("Pixel signing control files must be regular files");
      seen.add(key);
      if (!directory) files.add(key);
      for (let at = key.lastIndexOf("/"); at > 0; at = key.lastIndexOf("/", at - 1)) {
        parents.add(key.slice(0, at));
      }
    }
    if (index !== names.length || [...parents].some((parent) => files.has(parent))) {
      throw new Error("a Pixel archive parent is not a directory");
    }
  } finally {
    archive.close();
  }
}

const avbOptions = new Map([
  ["--prop", /^com\.android\.build\.[a-z_]+\.(?:fingerprint|os_version|security_patch):[A-Za-z0-9._:+/=-]+$/],
  ["--hash_algorithm", /^sha256$/],
  ["--padding_size", /^[0-9]+$/],
  ["--rollback_index", /^[0-9]+$/],
]);
const bootOptions = new Map([
  ["--header_version", /^[0-9]+$/],
  ["--os_version", /^[0-9]+(?:\.[0-9]+){0,2}$/],
  ["--os_patch_level", /^[0-9]{4}-[0-9]{2}-[0-9]{2}$/],
]);
const avbArgumentField = /^avb_(?:[a-z_]+_add_(?:hash|hashtree)_footer|vbmeta(?:_[a-z_]+)?)_args$/;
const bootArgumentFields = new Set(["mkbootimg_args", "mkbootimg_init_args", "mkbootimg_version_args", "recovery_mkbootimg_args"]);

/** Allows only the host tool arguments emitted by the reviewed Pixel product. */
export function admittedPixelToolArguments(name: string, value: string) {
  const options = avbArgumentField.test(name) ? avbOptions : bootArgumentFields.has(name) ? bootOptions : undefined;
  if (!options) return false;
  if (!value) return true;
  const args = value.trim().split(/\s+/);
  for (let i = 0; i < args.length; i += 2) {
    if (args[i] === firmwareFlag && name === "avb_vbmeta_args" && args[i + 1] === firmwareSource && args.indexOf(firmwareFlag) === i) continue;
    if (!options.get(args[i])?.test(args[i + 1] ?? "")) return false;
  }
  return true;
}
