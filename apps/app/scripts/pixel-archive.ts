import { openPromise } from "yauzl";

/** Admits host metadata as regular files and preserves leaf links in Android filesystem payloads. */
export async function admitPixelArchiveLayout(zip: string, names: readonly string[]) {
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
    if (!options.get(args[i])?.test(args[i + 1] ?? "")) return false;
  }
  return true;
}
