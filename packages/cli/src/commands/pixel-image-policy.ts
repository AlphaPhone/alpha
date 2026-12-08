// spec/release/os.md, "Story: Publish a signed OS update"
import { execFileSync, spawn, spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import { createWriteStream, openAsBlob } from "node:fs";
import { mkdtemp, open, readFile, readdir, rm, stat, writeFile } from "node:fs/promises";
import path from "node:path";
import { Transform } from "node:stream";
import { pipeline } from "node:stream/promises";

const policyMember = /^(?:SYSTEM|PRODUCT|SYSTEM_EXT|VENDOR|ODM)\/(?:[a-z_]+\/)*etc\/selinux\/[\w.-]*mac_permissions\.xml$/;
const policyName = /^[\w.-]*mac_permissions\.xml$/;
const partitions = ["system", "system_ext", "product", "vendor", "odm"] as const;
const policyLimit = 2 * 1024 ** 2;
export const pixelPolicyImageLimit = 12 * 1024 ** 3;
const hash = (bytes: Uint8Array) => createHash("sha256").update(bytes).digest("hex");

function output(program: string, args: string[], maxBuffer = policyLimit) {
  return execFileSync(program, args, { maxBuffer, stdio: ["ignore", "pipe", "pipe"] });
}

function inventory(archive: string) {
  const lines = output("unzip", ["-Z1", archive], 32 * 1024 ** 2).toString().trimEnd().split("\n");
  if (lines.length === 0 || lines.length !== new Set(lines).size) throw new Error("Invalid or duplicate Pixel ZIP members");
  return new Set(lines);
}

function recordedPolicies(value: unknown) {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw new Error("The signed release record lacks SDK-verified macPermissions");
  const result = new Map<string, string>();
  for (const [member, digest] of Object.entries(value)) {
    if (!policyMember.test(member)
      || typeof digest !== "string" || !/^[a-f0-9]{64}$/.test(digest)) throw new Error("Invalid SDK-verified Pixel policy entry");
    result.set(member, digest);
  }
  if (!result.has("SYSTEM/etc/selinux/plat_mac_permissions.xml")) throw new Error("The signed release record lacks the platform SELinux policy");
  return result;
}

function samePolicies(expected: Map<string, string>, actual: Map<string, string>, source: string) {
  for (const key of new Set([...expected.keys(), ...actual.keys()])) {
    if (actual.get(key) !== expected.get(key)) throw new Error(`Pixel ${source} SELinux policy differs from the signed release record: ${key}`);
  }
}

async function extract(archive: string, member: string, destination: string) {
  const child = spawn("unzip", ["-p", archive, member], { stdio: ["ignore", "pipe", "inherit"] });
  let size = 0;
  const checked = new Transform({
    transform(bytes: Buffer, _encoding, done) {
      size += bytes.length;
      done(size > pixelPolicyImageLimit ? new Error(`Pixel archive member exceeds its bound: ${member}`) : null, bytes);
    },
  });
  const status = new Promise<void>((resolve, reject) => {
    child.once("error", reject);
    child.once("close", (code) => code === 0 ? resolve() : reject(new Error(`Failed to extract Pixel archive member ${member}`)));
  });
  try {
    await Promise.all([pipeline(child.stdout, checked, createWriteStream(destination, { flags: "wx", mode: 0o600 })), status]);
  } finally {
    child.kill();
  }
  if (!size) throw new Error(`Empty Pixel archive member ${member}`);
}

async function header(file: string) {
  const fd = await open(file, "r");
  try {
    const data = Buffer.alloc(1082);
    if ((await fd.read(data, 0, data.length, 0)).bytesRead !== data.length) throw new Error("Truncated Pixel partition image");
    return data;
  } finally {
    await fd.close();
  }
}

async function digestFile(file: string) {
  const digest = createHash("sha256");
  for await (const chunk of (await openAsBlob(file)).stream()) digest.update(chunk);
  return digest.digest("hex");
}

function directory(image: string, name: string, debugfs: string) {
  const entries = new Map<string, number>();
  for (const row of output(debugfs, ["-R", `ls -p ${name}`, image]).toString().trim().split("\n")) {
    if (row === "" || row.startsWith("/0/")) continue;
    const match = /^\/(\d+)\/([0-7]+)\/\d+\/\d+\/([^/]+)\/[^/]*\/$/.exec(row);
    if (!match) throw new Error(`Unreadable Pixel filesystem directory ${name}`);
    const [, inode, mode, entry] = match;
    if (inode && mode && entry) {
      if (entries.has(entry)) throw new Error(`Duplicate Pixel filesystem entry in ${name}`);
      entries.set(entry, Number.parseInt(mode, 8) >>> 12);
    }
  }
  if (entries.get(".") !== 4 || entries.get("..") !== 4) throw new Error(`Unverified Pixel filesystem directory ${name}`);
  return entries;
}

const policyDirectoryAliases = new Map<string, readonly [string, string]>([
  ["system:/etc", ["/system/etc", "system:/system/etc"]],
  ["system:/odm/etc", ["/vendor/odm/etc", "vendor:/odm/etc"]],
  ["system:/system/product", ["/product", "product:/"]],
  ["system:/system/system_ext", ["/system_ext", "system_ext:/"]],
  ["system:/system/vendor", ["/vendor", "vendor:/"]],
]);

type FactoryPolicyRead = {
  readonly policies: Map<string, string>;
  readonly directories: Set<string>;
  readonly aliasDestinations: Set<string>;
};

function imagePolicies(image: string, partition: string, debugfs: string, observed: FactoryPolicyRead) {
  const cached = new Map<string, Map<string, number>>();
  function entries(dir: string) {
    const existing = cached.get(dir);
    if (existing) return existing;
    const result = directory(image, dir, debugfs);
    observed.directories.add(`${partition}:${dir}`);
    cached.set(dir, result);
    return result;
  }
  const roots = partition === "system" ? ["", "/system"] : [""];
  const nested = partition === "system" ? ["", "product/", "system_ext/", "vendor/", "vendor/odm/", "odm/"] :
    partition === "vendor" ? ["", "odm/"] : [""];
  for (const root of roots) for (const prefix of nested) {
    let dir = "";
    const relative = `${prefix}etc/selinux`;
    const present = `${root}/${relative}`.split("/").filter(Boolean).every((part) => {
      const kind = entries(dir || "/").get(part);
      if (kind === undefined) return false;
      dir += `/${part}`;
      if (kind === 4) return true;
      const location = `${partition}:${dir}`;
      const alias = policyDirectoryAliases.get(location);
      if (kind === 10 && alias) {
        const target = /^Fast link dest: "([^"\r\n]+)"$/m.exec(output(debugfs, ["-R", `stat ${dir}`, image]).toString())?.[1];
        if (target === alias[0]) {
          observed.aliasDestinations.add(alias[1]);
          return false;
        }
      }
      throw new Error(`Unverified Pixel policy directory entry ${location}`);
    });
    if (!present) continue;
    for (const [name, type] of entries(dir)) {
      if (!policyName.test(name)) continue;
      const key = `${partition.toUpperCase()}/${relative}/${name}`;
      if (type !== 8 || observed.policies.has(key)) throw new Error(`Ambiguous or non-regular Pixel SELinux policy ${key}`);
      const bytes = output(debugfs, ["-R", `cat ${dir}/${name}`, image]);
      if (bytes.length === 0) throw new Error(`Empty Pixel SELinux policy ${key}`);
      observed.policies.set(key, hash(bytes));
    }
  }
}

type PixelPolicyFiles = {
  readonly targetFiles: string;
  readonly factory: string;
  readonly ota: string;
  readonly macPermissions: unknown;
  readonly tools: string;
  readonly work: string;
};

/** Binds the SDK-signed loose policy bytes to the factory filesystem and the full OTA's verified partition contents. */
export async function verifyPixelImagePolicy({ targetFiles, factory, ota, macPermissions, tools, work }: PixelPolicyFiles) {
  const expected = recordedPolicies(macPermissions);
  const staged = new Map<string, string>();
  for (const member of inventory(targetFiles)) {
    if (!policyMember.test(member)) continue;
    if (!expected.has(member)) throw new Error(`Unreviewed Pixel target-files policy ${member}`);
    staged.set(member, hash(output("unzip", ["-p", targetFiles, member])));
  }
  samePolicies(expected, staged, "target-files");
  const factoryMembers = inventory(factory);
  const otaMembers = inventory(ota);
  if (!otaMembers.has("payload.bin")) throw new Error("Missing Pixel OTA payload");
  const scratch = await mkdtemp(path.join(work, "image-policy-"));
  try {
    const payload = path.join(scratch, "payload.bin");
    await extract(ota, "payload.bin", payload);
    const selected = partitions.filter((p) => factoryMembers.has(`${p}.img`));
    if (!selected.includes("system") || !selected.includes("vendor")) throw new Error("Missing Pixel factory policy partitions");
    const extractor = path.join(tools, "ota_extractor");
    const extracted = spawnSync(extractor, [`--payload=${payload}`, `--output_dir=${scratch}`, `--partitions=${partitions.join(",")}`, "--single_thread=true"],
      { encoding: "utf8", maxBuffer: policyLimit, timeout: 60 * 60 * 1000 });
    if (extracted.error) throw extracted.error;
    if (extracted.status !== 0) throw new Error(`The pinned OTA extractor refused the Pixel payload: ${extracted.stderr.slice(-2048)}`);
    const verified = [...extracted.stderr.matchAll(/\bExtracted partition (\w+)$/gm)].map((match) => match[1]).sort();
    if (verified.join() !== [...selected].sort().join()) throw new Error("Pixel OTA contains missing, extra or duplicate verified policy partitions");
    const reconstructed = (await readdir(scratch)).filter((name) => name.endsWith(".img")).sort();
    if (reconstructed.join() !== selected.map((p) => `${p}.img`).sort().join()) throw new Error("Pixel factory and OTA policy partition inventories differ");
    const observed: FactoryPolicyRead = { policies: new Map(), directories: new Set(), aliasDestinations: new Set() };
    for (const partition of selected) {
      const name = `${partition}.img`;
      const otaImage = path.join(scratch, name);
      const size = (await stat(otaImage)).size;
      if (size <= 0 || size > pixelPolicyImageLimit) throw new Error(`Invalid Pixel OTA partition size: ${name}`);
      const packed = path.join(scratch, "factory.img");
      await extract(factory, name, packed);
      const initial = await header(packed);
      let raw = packed;
      if (initial.readUInt32LE() === 0xed26ff3a) {
        if (initial.readUInt32LE(12) * initial.readUInt32LE(16) !== size) throw new Error(`Unexpected sparse Pixel partition size: ${name}`);
        raw = path.join(scratch, "expanded.img");
        output(path.join(tools, "simg2img"), [packed, raw]);
      }
      if ((await stat(raw)).size !== size || await digestFile(raw) !== await digestFile(otaImage)) throw new Error(`Pixel factory and OTA partition differ: ${name}`);
      if ((await header(raw)).readUInt16LE(1080) !== 0xef53) throw new Error(`Unsupported Pixel policy filesystem: ${name}`);
      imagePolicies(raw, partition, path.join(tools, "debugfs_static"), observed);
      await rm(otaImage);
      await rm(packed);
      if (raw !== packed) await rm(raw);
    }
    for (const destination of observed.aliasDestinations) {
      if (!observed.directories.has(destination)) throw new Error(`Missing Pixel policy directory alias destination ${destination}`);
    }
    samePolicies(expected, observed.policies, "factory");
    const sorted = Object.fromEntries([...expected.keys()].sort().map((key) => [key, expected.get(key)]));
    return {
      schema: 1 as const, policyCount: expected.size, macPermissionsSha256: hash(Buffer.from(JSON.stringify(sorted))),
      targetFilesSha256: await digestFile(targetFiles), factorySha256: await digestFile(factory), otaSha256: await digestFile(ota),
    };
  } finally {
    await rm(scratch, { recursive: true, force: true });
  }
}

if (import.meta.main) {
  const [targetFiles, factory, ota, record, tools, work, receipt] = process.argv.slice(2);
  if (!targetFiles || !factory || !ota || !record || !tools || !work || !receipt) throw new Error("Missing Pixel policy verification inputs");
  if ((await stat(record)).size > policyLimit) throw new Error("The signed release record exceeds its size bound");
  const bytes = await readFile(record);
  const contents: unknown = JSON.parse(bytes.toString("utf8"));
  if (!contents || typeof contents !== "object" || !("macPermissions" in contents)) throw new Error("The signed release record lacks SDK-verified macPermissions");
  const policy = await verifyPixelImagePolicy({ targetFiles, factory, ota, macPermissions: contents.macPermissions, tools, work });
  await writeFile(receipt, JSON.stringify({ ...policy, releaseRecordSha256: hash(bytes) }), { flag: "wx", mode: 0o600 });
}
