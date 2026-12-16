// spec/release/os.md, "Story: Publish a signed OS update"
import { execFile, execFileSync, spawn, spawnSync } from "node:child_process";
import assert from "node:assert/strict";
import { createHash, X509Certificate } from "node:crypto";
import { createWriteStream, openAsBlob } from "node:fs";
import { mkdir, mkdtemp, open, readFile, readdir, rm, stat, writeFile } from "node:fs/promises";
import path from "node:path";
import { Transform } from "node:stream";
import { fileURLToPath } from "node:url";
import { pipeline } from "node:stream/promises";
import { promisify } from "node:util";

const policyMember = /^(?:SYSTEM|PRODUCT|SYSTEM_EXT|VENDOR|ODM)\/(?:[a-z_]+\/)*etc\/selinux\/[\w.-]*mac_permissions\.xml$/;
const policyName = /^[\w.-]*mac_permissions\.xml$/;
const partitions = ["system", "system_ext", "product", "vendor", "odm"] as const;
const policyLimit = 2 * 1024 ** 2;
export const pixelPolicyImageLimit = 12 * 1024 ** 3;
const hash = (bytes: Uint8Array) => createHash("sha256").update(bytes).digest("hex");

function output(program: string, args: string[], maxBuffer = policyLimit) {
  return execFileSync(program, args, { maxBuffer, stdio: ["ignore", "pipe", "pipe"] });
}

const execFileAsync = promisify(execFile);

async function outputAsync(program: string, args: string[], maxBuffer = policyLimit): Promise<Buffer> {
  const { stdout } = await execFileAsync(program, args, { maxBuffer, encoding: "buffer" });
  return stdout;
}

async function runAll<T>(tasks: readonly Promise<T>[]): Promise<T[]> {
  const results = await Promise.allSettled(tasks);
  const failed = results.find((result): result is PromiseRejectedResult => result.status === "rejected");
  if (failed) throw failed.reason;
  return results.map((result) => (result as PromiseFulfilledResult<T>).value);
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
    const extracted = spawnSync(extractor, [`--payload=${payload}`, `--output_dir=${scratch}`, `--partitions=${partitions.join(",")}`],
      { encoding: "utf8", maxBuffer: policyLimit, timeout: 60 * 60 * 1000 });
    if (extracted.error) throw extracted.error;
    if (extracted.status !== 0) throw new Error(`The pinned OTA extractor refused the Pixel payload: ${extracted.stderr.slice(-2048)}`);
    const verified = [...extracted.stderr.matchAll(/\bExtracted partition (\w+)$/gm)].map((match) => match[1]).sort();
    if (verified.join() !== [...selected].sort().join()) throw new Error("Pixel OTA contains missing, extra or duplicate verified policy partitions");
    const reconstructed = (await readdir(scratch)).filter((name) => name.endsWith(".img")).sort();
    if (reconstructed.join() !== selected.map((p) => `${p}.img`).sort().join()) throw new Error("Pixel factory and OTA policy partition inventories differ");
    const perPartition = await runAll(selected.map(async (partition): Promise<FactoryPolicyRead> => {
      const name = `${partition}.img`;
      const otaImage = path.join(scratch, name);
      const packed = path.join(scratch, `factory-${partition}.img`);
      let raw = packed;
      try {
        const size = (await stat(otaImage)).size;
        if (size <= 0 || size > pixelPolicyImageLimit) throw new Error(`Invalid Pixel OTA partition size: ${name}`);
        await extract(factory, name, packed);
        const initial = await header(packed);
        if (initial.readUInt32LE() === 0xed26ff3a) {
          if (initial.readUInt32LE(12) * initial.readUInt32LE(16) !== size) throw new Error(`Unexpected sparse Pixel partition size: ${name}`);
          raw = path.join(scratch, `expanded-${partition}.img`);
          await outputAsync(path.join(tools, "simg2img"), [packed, raw]);
        }
        if ((await stat(raw)).size !== size) throw new Error(`Pixel factory and OTA partition differ: ${name}`);
        const [rawDigest, otaDigest] = await runAll([digestFile(raw), digestFile(otaImage)]);
        if (rawDigest !== otaDigest) throw new Error(`Pixel factory and OTA partition differ: ${name}`);
        if ((await header(raw)).readUInt16LE(1080) !== 0xef53) throw new Error(`Unsupported Pixel policy filesystem: ${name}`);
        const partObserved: FactoryPolicyRead = { policies: new Map(), directories: new Set(), aliasDestinations: new Set() };
        imagePolicies(raw, partition, path.join(tools, "debugfs_static"), partObserved);
        return partObserved;
      } finally {
        await rm(otaImage, { force: true });
        await rm(packed, { force: true });
        if (raw !== packed) await rm(raw, { force: true });
      }
    }));
    const observed: FactoryPolicyRead = { policies: new Map(), directories: new Set(), aliasDestinations: new Set() };
    for (const partObserved of perPartition) {
      for (const [key, value] of partObserved.policies) {
        if (observed.policies.has(key)) throw new Error(`Ambiguous or non-regular Pixel SELinux policy ${key}`);
        observed.policies.set(key, value);
      }
      for (const dir of partObserved.directories) observed.directories.add(dir);
      for (const dest of partObserved.aliasDestinations) observed.aliasDestinations.add(dest);
    }
    for (const destination of observed.aliasDestinations) {
      if (!observed.directories.has(destination)) throw new Error(`Missing Pixel policy directory alias destination ${destination}`);
    }
    samePolicies(expected, observed.policies, "factory");
    const sorted = Object.fromEntries([...expected.keys()].sort().map((key) => [key, expected.get(key)]));
    const [targetFilesSha256, factorySha256, otaSha256] = await runAll([digestFile(targetFiles), digestFile(factory), digestFile(ota)]);
    return {
      schema: 1 as const, policyCount: expected.size, macPermissionsSha256: hash(Buffer.from(JSON.stringify(sorted))),
      targetFilesSha256, factorySha256, otaSha256,
    };
  } finally {
    await rm(scratch, { recursive: true, force: true });
  }
}

type ImageDigest = { readonly sizeBytes: number; readonly sha256: string };
type Extent = { readonly start: number; readonly blocks: number };
type BridgePartition = {
  readonly name: string;
  readonly target: ImageDigest;
  readonly source: ImageDigest | null;
  readonly sourceOperations: number;
  readonly extents: Record<string, Extent>;
  readonly verity: { readonly hashAlgorithm: string; readonly salt: string; readonly fecRoots: number };
  readonly postinstall: readonly [boolean, string, string, boolean];
};
type BridgeManifest = {
  readonly minor: number; readonly timestamp: number; readonly securityPatch: string;
  readonly blockSize: number; readonly dynamic: readonly string[]; readonly groups: string;
  readonly properties: Readonly<Record<string, string>>;
  readonly partitions: readonly BridgePartition[];
};

const androidManifest = String.raw`
import base64, hashlib, json, pathlib, re, struct, sys
from importlib.util import spec_from_file_location, module_from_spec
schema = pathlib.Path("/srv/aosp/system/update_engine/scripts/update_metadata_pb2.py")
if hashlib.sha256(schema.read_bytes()).hexdigest() != "b34ed8787dd27192b4ec44c5e26ceecf609b88ba569af66490787f725f5b8ab1":
    raise ValueError("Unreviewed Android update_engine protobuf schema")
spec = spec_from_file_location("update_metadata_pb2", schema)
module = module_from_spec(spec)
spec.loader.exec_module(module)
with open(sys.argv[1], "rb") as payload:
    header = payload.read(24)
    magic, major, length, siglen = struct.unpack(">4sQQI", header)
    if magic != b"CrAU" or major != 2 or not 0 < length <= 32*1024*1024 or not 0 < siglen <= 65536:
        raise ValueError("Invalid signed Android payload header")
    data = payload.read(length)
    if len(data) != length or str(24 + length) != sys.argv[2] or base64.b64encode(hashlib.sha256(header+data).digest()).decode() != sys.argv[3]:
        raise ValueError("Pixel payload metadata differs from its signed properties")
    manifest = module.DeltaArchiveManifest.FromString(data)
if not manifest.IsInitialized() or manifest.partial_update or manifest.block_size != 4096 or not 0 < len(manifest.partitions) <= 128:
    raise ValueError("Invalid or partial Pixel manifest")
def image(info):
    if not 0 < info.size <= 12*(1024**3) or len(info.hash) != 32:
        raise ValueError("Missing, oversized or unhashed Pixel partition")
    return dict(sizeBytes=info.size, sha256=info.hash.hex())
def extent(e, size):
    if not e.HasField("start_block") or not e.num_blocks or (e.start_block + e.num_blocks)*manifest.block_size > size:
        raise ValueError("Invalid Pixel partition extent")
    return dict(start=e.start_block, blocks=e.num_blocks)
partitions = []
for p in manifest.partitions:
    if not re.fullmatch("[a-z][a-z0-9_]{0,63}", p.partition_name) or not p.operations:
        raise ValueError("Invalid Pixel partition name or empty operations")
    target = image(p.new_partition_info)
    source = image(p.old_partition_info) if p.HasField("old_partition_info") else None
    ops = 0
    for op in p.operations:
        kind = module.InstallOperation.Type.Name(op.type)
        reads = kind in {"SOURCE_COPY","SOURCE_BSDIFF","BROTLI_BSDIFF","PUFFDIFF","ZUCCHINI","LZ4DIFF_BSDIFF","LZ4DIFF_PUFFDIFF"}
        if reads != bool(op.src_extents) or (reads and (source is None or len(op.src_sha256_hash) != 32)):
            raise ValueError("Unverified Pixel source operation")
        if not op.dst_extents:
            raise ValueError("Pixel operation has no destination")
        for region in op.dst_extents:
            extent(region, target["sizeBytes"])
        if reads:
            for region in op.src_extents:
                extent(region, source["sizeBytes"])
            ops += 1
    extents = {name:extent(getattr(p,name),target["sizeBytes"]) for name in
        ("hash_tree_data_extent","hash_tree_extent","fec_data_extent","fec_extent") if p.HasField(name)}
    for data, output in (("hash_tree_data_extent","hash_tree_extent"),("fec_data_extent","fec_extent")):
        if (data in extents) != (output in extents) or data in extents and extents[data]["start"]+extents[data]["blocks"] > extents[output]["start"]:
            raise ValueError("Incomplete or overlapping Pixel verity extents")
    if ("hash_tree_extent" in extents and not p.hash_tree_algorithm) or ("fec_extent" in extents and not p.fec_roots):
        raise ValueError("Missing Pixel verity parameters")
    partitions.append(dict(name=p.partition_name,source=source,target=target,sourceOperations=ops,extents=extents,
        verity=dict(hashAlgorithm=p.hash_tree_algorithm,salt=p.hash_tree_salt.hex(),fecRoots=p.fec_roots if "fec_extent" in extents else 0),
        postinstall=[p.run_postinstall,p.postinstall_path,p.filesystem_type,p.postinstall_optional]))
groups = manifest.dynamic_partition_metadata
print(json.dumps(dict(minor=manifest.minor_version,timestamp=manifest.max_timestamp,securityPatch=manifest.security_patch_level,
    blockSize=manifest.block_size,groups=hashlib.sha256(groups.SerializeToString(deterministic=True)).hexdigest(),
    dynamic=sorted(n for g in groups.groups for n in g.partition_names),partitions=partitions)))
`;

function objectOf(value: unknown, name: string): Record<string, unknown> {
  assert(value && typeof value === "object" && !Array.isArray(value), `Invalid Pixel ${name}`);
  return Object.fromEntries(Object.entries(value));
}

function fields(bytes: Buffer) {
  const map = new Map<string, string>();
  for (const line of bytes.toString("utf8").trimEnd().split("\n")) {
    const match = /^([\w-]+)=(.*)$/.exec(line);
    assert(match && !map.has(match[1]), "Duplicate or invalid OTA metadata field");
    map.set(match[1], match[2].trim());
  }
  return Object.fromEntries(map);
}

function rollbackValues(value: unknown) {
  assert(Array.isArray(value) && value.length > 0, "Missing AVB rollback indices");
  const result = new Map<string, bigint>();
  const locations = new Set<number>();
  for (const row of value) {
    const { partition, location, index } = objectOf(row, "AVB rollback index");
    assert(typeof location === "number" && Number.isSafeInteger(location) && location >= 0 && !locations.has(location) &&
      typeof partition === "string" && /^[a-z][a-z0-9_]+$/.test(partition) &&
      typeof index === "string" && /^\d+$/.test(index), "Invalid or duplicate AVB rollback location");
    result.set(`${partition}@${location}`, BigInt(index));
    locations.add(location);
  }
  return result;
}

async function verifiedImage(image: string, expected: ImageDigest) {
  const info = await stat(image);
  assert(info.isFile() && info.size === expected.sizeBytes && await digestFile(image) === expected.sha256,
    `Reconstructed Pixel partition differs: ${path.basename(image)}`);
}

function verifiedVerity(delta: BridgeManifest, canonicalVbmeta: readonly string[]) {
  const bound = new Set<string>();
  for (const info of canonicalVbmeta) for (const descriptor of info.matchAll(/^    Hashtree descriptor:\n((?:      [^\n]+\n)+)/gm)) {
    const fields = new Map<string, string>();
    for (const line of descriptor[1].trimEnd().split("\n")) {
      const match = /^      (Version of dm-verity|[\w ]+):\s*(.*)$/.exec(line);
      assert(match && !fields.has(match[1]), "Invalid AVB hashtree descriptor field");
      fields.set(match[1], match[2].trim());
    }
    assert(fields.get("Version of dm-verity") === "1", "Invalid AVB dm-verity version");
    const name = fields.get("Partition Name") ?? "";
    if (!delta.dynamic.includes(name)) continue;
    assert(!bound.has(name), `Ambiguous Pixel AVB hashtree: ${name}`);
    bound.add(name);
    const partition = delta.partitions.find(p => p.name === name);
    assert(partition, `Missing dynamic Pixel partition: ${name}`);
    const number = (key: string) => {
      const match = /^(\d+)(?: bytes)?$/.exec(fields.get(key) ?? "");
      assert(match && Number.isSafeInteger(Number(match[1])), `Invalid AVB descriptor ${key}`);
      return Number(match[1]);
    };
    assert(number("Data Block Size") === delta.blockSize && number("Hash Block Size") === delta.blockSize,
      "AVB and delta block sizes differ");
    const region = (bytes: number, count: number): Extent => {
      assert(count > 0 && bytes % delta.blockSize === 0 && count % delta.blockSize === 0 &&
        bytes + count <= partition.target.sizeBytes, "Invalid AVB protected region");
      return { start: bytes / delta.blockSize, blocks: count / delta.blockSize };
    };
    const roots = number("FEC num roots");
    const fecOffset = number("FEC offset");
    const tree = { hash_tree_data_extent: region(0, number("Image Size")), hash_tree_extent: region(number("Tree Offset"), number("Tree Size")) };
    assert.deepEqual(partition.extents, roots ? { ...tree, fec_data_extent: region(0, fecOffset),
      fec_extent: region(fecOffset, number("FEC size")) } : tree, `Pixel bridge verity differs from signed AVB: ${name}`);
    assert.deepEqual(partition.verity, { hashAlgorithm: fields.get("Hash Algorithm"), salt: fields.get("Salt"), fecRoots: roots },
      `Pixel bridge verity parameters differ from signed AVB: ${name}`);
  }
  assert.deepEqual([...bound].sort(), [...delta.dynamic].sort(), "Missing signed AVB hashtree for a dynamic Pixel partition");
}

/** Compares every reconstructed partition with both signed identities and keeps the actual source operations and verity extents. */
export async function verifyBridgePartitions(
  source: BridgeManifest, target: BridgeManifest, delta: BridgeManifest,
  directories: { readonly source: string; readonly target: string; readonly delta: string }, canonicalVbmeta: readonly string[],
) {
  for (const { properties } of [source, target, delta]) {
    assert((properties.POWERWASH ?? "0") === "0" && (properties.SPL_DOWNGRADE ?? "0") === "0" &&
      (properties.SWITCH_SLOT_ON_REBOOT ?? "1") === "1" && (properties.RUN_POST_INSTALL ?? "1") === "1",
    "Unsafe Pixel update_engine install properties");
  }
  assert(source.minor === 0 && target.minor === 0 && delta.minor > 0, "Expected two full Pixel payloads and a source-bound delta");
  assert(source.timestamp < target.timestamp && target.timestamp === delta.timestamp && target.securityPatch >= source.securityPatch &&
    target.securityPatch === delta.securityPatch, "Pixel payload timestamps or security patches do not advance safely");
  assert(target.groups === delta.groups && delta.blockSize === target.blockSize, "Pixel target dynamic partition layouts differ");
  const names = (m: BridgeManifest) => m.partitions.map(p => p.name).sort();
  const listed = names(target);
  assert(listed.includes("vbmeta") && listed.includes("system") && listed.length === new Set(listed).size,
    "Missing or duplicate Pixel partition");
  assert.deepEqual(names(source), listed, "Source and canonical target partition inventories differ");
  assert.deepEqual(names(delta), listed, "Canonical and incremental target partition inventories differ");
  for (const directory of Object.values(directories)) {
    const actual = await readdir(directory, { withFileTypes: true });
    assert.deepEqual(actual.map(f => f.isFile() ? f.name : "").sort(), listed.map(n => n + ".img"),
      "Reconstructed Pixel partition inventory differs");
  }
  const system = delta.partitions.find(p => p.name === "system");
  assert(system?.postinstall[0] && delta.dynamic.includes("system") &&
    system.extents.hash_tree_extent && system.extents.fec_extent, "Missing verity tree or FEC for Pixel system postinstall");
  verifiedVerity(delta, canonicalVbmeta);
  assert(delta.partitions.some(p => p.sourceOperations > 0), "No verified operations read the Pixel source");
  const checked: { readonly applied: BridgePartition; readonly previous: BridgePartition; readonly canonical: BridgePartition }[] = [];
  for (const applied of delta.partitions) {
    const previous = source.partitions.find(p => p.name === applied.name);
    const canonical = target.partitions.find(p => p.name === applied.name);
    assert(previous && canonical, `Missing canonical Pixel partition: ${applied.name}`);
    assert(!previous.source && !canonical.source, "Canonical Pixel update unexpectedly depends on a source partition");
    if (applied.source !== null) assert.deepEqual(applied.source, previous.target, `Incremental source differs: ${applied.name}`);
    assert.deepEqual(applied.target, canonical.target, `Incremental target differs: ${applied.name}`);
    assert.deepEqual(applied.postinstall, canonical.postinstall, `Incremental postinstall differs: ${applied.name}`);
    checked.push({ applied, previous, canonical });
  }
  return runAll(checked.map(async ({ applied, previous, canonical }): Promise<BridgePartition & { readonly prior: ImageDigest }> => {
    const image = applied.name + ".img";
    await runAll([
      verifiedImage(path.join(directories.source, image), previous.target),
      verifiedImage(path.join(directories.target, image), canonical.target),
      verifiedImage(path.join(directories.delta, image), canonical.target),
    ]);
    return { ...applied, prior: previous.target };
  }));
}

type BridgeFile = { readonly ota: string; readonly record: string };

async function verifyPixelBridge(source: BridgeFile, target: BridgeFile, delta: BridgeFile, tools: string, work: string) {
  const scratch = await mkdtemp(path.join(work, "pixel-bridge-"));
  const publicKeys = new URL("../../../../apps/app/aosp/signing/public/", import.meta.url);
  const cert = fileURLToPath(new URL("releasekey.x509.pem", publicKeys));
  const otaSigner = hash(new X509Certificate(await readFile(cert)).raw);
  const avbSigner = hash(await readFile(new URL("avb_pkmd.bin", publicKeys)));
  try {
    async function inspect(file: BridgeFile, role: "source" | "target" | "delta", inputDir?: string) {
      assert((await stat(file.record)).size <= policyLimit, "Oversized Pixel SDK release record");
      const bytes = await readFile(file.record);
      const record = objectOf(JSON.parse(bytes.toString()), "SDK release record");
      const build = objectOf(record.build, "build");
      const artifacts = objectOf(record.artifacts, "SDK artifacts");
      const ota = objectOf(artifacts.ota, "SDK OTA");
      const signedTargets = objectOf(artifacts.signedTargetFiles, "SDK signed target files");
      const avb = objectOf(record.verifiedBoot, "SDK verified boot");
      const certificates = objectOf(record.certificates, "SDK signer identities");
      const sdkPayload = objectOf(record.payload, "SDK payload");
      assert(record.schema === 1 && record.kind === "aosp-release-compatibility" && record.channel === "stable" &&
        record.device === "stallion" && record.product === "alpha_stallion_phone" && record.downgradeAllowed === false &&
        Array.isArray(record.problems) && record.problems.length === 0 && certificates.releasekey === otaSigner &&
        avb.publicKeySha256 === avbSigner && typeof signedTargets.sha256 === "string" && /^[a-f0-9]{64}$/.test(signedTargets.sha256),
      "Unrecognized Pixel record, signer or channel");
      const archiveSha256 = await digestFile(file.ota);
      assert((await stat(file.ota)).size === ota.sizeBytes && archiveSha256 === ota.sha256 &&
        (role === "delta" ? ota.type === "incremental" : ota.type === "full" && ota.incrementalFrom === null),
      "Pixel archive differs from the SDK release record");
      const members = inventory(file.ota);
      for (const name of ["payload.bin", "payload_properties.txt", "META-INF/com/android/metadata"]) assert(members.has(name), `Missing ${name}`);
      const metadata = fields(output("unzip", ["-p", file.ota, "META-INF/com/android/metadata"]));
      const properties = fields(output("unzip", ["-p", file.ota, "payload_properties.txt"]));
      const sdkMeta = objectOf(sdkPayload.metadata, "SDK OTA metadata");
      for (const [key, value] of Object.entries(metadata)) assert.equal(value, String(sdkMeta[key]).trim(), `SDK OTA metadata differs: ${key}`);
      assert(Object.keys(metadata).length === Object.keys(sdkMeta).length && metadata["ota-type"] === "AB" &&
        metadata["pre-device"] === record.device && metadata["post-build"] === build.fingerprint &&
        metadata["post-build-incremental"] === build.incremental && metadata["post-sdk-level"] === build.sdk &&
        metadata["post-security-patch-level"] === build.securityPatch && metadata["post-timestamp"] === build.dateUtc &&
        /^\d{4}-\d{2}-\d{2}$/.test(metadata["post-security-patch-level"]) && !Object.hasOwn(metadata, "ota-wipe") &&
        !Object.hasOwn(metadata, "ota-downgrade") && !Object.hasOwn(metadata, "spl-downgrade"), "Unsafe Pixel target metadata");
      const payload = path.join(scratch, role + ".bin");
      const images = path.join(scratch, role);
      await mkdir(images);
      await extract(file.ota, "payload.bin", payload);
      const size = (await stat(payload)).size;
      const payloadSha256 = await digestFile(payload);
      assert.deepEqual(properties, sdkPayload.properties, "Pixel payload properties differ from the SDK record");
      assert(payloadSha256 === sdkPayload.sha256 && size === sdkPayload.sizeBytes && properties.FILE_SIZE === String(size) &&
        properties.FILE_HASH === Buffer.from(payloadSha256, "hex").toString("base64"), "Pixel payload differs from its recorded digest");
      const env = { ...process.env, PATH: tools + path.delimiter + process.env.PATH, TMPDIR: scratch };
      execFileSync(path.join(tools, "check_ota_package_signature"), [cert, file.ota], { env, maxBuffer: policyLimit, timeout: 3600000 });
      const decoded = output("python3", ["-I", "-c", androidManifest, payload, properties.METADATA_SIZE, properties.METADATA_HASH]);
      const signedManifest = JSON.parse(decoded.toString()) as Omit<BridgeManifest, "properties">;
      const manifest = { ...signedManifest, properties };
      assert(/^[1-9][0-9]*$/.test(metadata["post-timestamp"]) && manifest.timestamp === Number(metadata["post-timestamp"]) &&
        manifest.securityPatch === build.securityPatch, "Pixel payload build differs from OTA metadata");
      const args = [`--payload=${payload}`, `--output_dir=${images}`];
      if (inputDir) args.push(`--input_dir=${inputDir}`);
      execFileSync(path.join(tools, "ota_extractor"), args, { env, maxBuffer: 8 * 1024 ** 2, timeout: 3600000 });
      await rm(payload);
      return { images, manifest, build, avb, certificates, ota, signedTargets, metadata,
        recordSha256: hash(bytes), archiveSha256, payloadSha256 };
    }
    const previous = await inspect(source, "source");
    const canonical = await inspect(target, "target");
    const applied = await inspect(delta, "delta", previous.images);
    assert(applied.archiveSha256 !== canonical.archiveSha256 && previous.archiveSha256 !== canonical.archiveSha256 &&
      objectOf(applied.ota.incrementalFrom, "delta source").sha256 === previous.signedTargets.sha256 &&
      applied.metadata["pre-build"] === previous.build.fingerprint && applied.metadata["pre-build-incremental"] === previous.build.incremental &&
      !previous.metadata["pre-build"] && !canonical.metadata["pre-build"] &&
      typeof canonical.build.vendorSecurityPatch === "string" && typeof previous.build.vendorSecurityPatch === "string" &&
      canonical.build.vendorSecurityPatch >= previous.build.vendorSecurityPatch, "Pixel bridge does not bind the prior signed build");
    assert.deepEqual(applied.build, canonical.build, "Pixel bridge SDK target build differs");
    assert(applied.signedTargets.sha256 === canonical.signedTargets.sha256 && applied.signedTargets.sizeBytes === canonical.signedTargets.sizeBytes,
      "Pixel bridge SDK target files differ");
    assert.deepEqual(applied.certificates, canonical.certificates, "Pixel bridge target signing certificates differ");
    assert.deepEqual(previous.certificates, canonical.certificates, "Pixel bridge source signing certificates differ");
    assert.deepEqual(applied.avb, canonical.avb, "Pixel bridge target AVB differs");
    const from = rollbackValues(previous.avb.rollbackIndexes);
    const to = rollbackValues(canonical.avb.rollbackIndexes);
    assert(from.size === to.size && [...from].every(([name, index]) => (to.get(name) ?? -1n) >= index), "Pixel AVB rollback indices regressed");
    const canonicalVbmeta: string[] = [];
    for (const release of [previous, canonical, applied]) {
      const images = objectOf(release.avb.images, "verified AVB image digests");
      assert(Object.hasOwn(images, "vbmeta"), "Missing Pixel AVB root");
      for (const [partition, digest] of Object.entries(images)) {
        assert(release.manifest.partitions.find(p => p.name === partition)?.target.sha256 === digest && typeof digest === "string",
          `Pixel partition differs from SDK AVB verification: ${partition}`);
        if (release === canonical && /^vbmeta(?:_|$)/.test(partition)) {
          canonicalVbmeta.push(output(path.join(tools, "avbtool"), ["info_image", "--image", path.join(canonical.images, partition + ".img")]).toString());
        }
      }
    }
    const partitions = await verifyBridgePartitions(previous.manifest, canonical.manifest, applied.manifest,
      { source: previous.images, target: canonical.images, delta: applied.images }, canonicalVbmeta);
    const binding = (v: typeof previous) => ({ recordSha256: v.recordSha256, otaSha256: v.archiveSha256,
      payloadSha256: v.payloadSha256, signedTargetsSha256: v.signedTargets.sha256, fingerprint: v.build.fingerprint });
    return { schema: "alpha-pixel-bridge-verification/v1", source: binding(previous), target: binding(canonical), bridge: binding(applied),
      otaCertificateSha256: otaSigner, avbPublicKeySha256: avbSigner, minorVersion: applied.manifest.minor, blockSize: applied.manifest.blockSize, partitions };
  } finally {
    await rm(scratch, { recursive: true, force: true });
  }
}

if (import.meta.main && process.argv[2] === "bridge") {
  const args = process.argv.slice(3);
  assert(args.length === 9 && args.every(Boolean), "Missing Pixel bridge verification inputs");
  const [source, target, delta, priorRecord, fullRecord, deltaRecord, tools, work, receipt] = args;
  const proof = await verifyPixelBridge({ ota: source, record: priorRecord }, { ota: target, record: fullRecord },
    { ota: delta, record: deltaRecord }, tools, work);
  await writeFile(receipt, JSON.stringify(proof), { flag: "wx", mode: 0o600 });
} else if (import.meta.main) {
  const [targetFiles, factory, ota, record, tools, work, receipt] = process.argv.slice(2);
  if (!targetFiles || !factory || !ota || !record || !tools || !work || !receipt) throw new Error("Missing Pixel policy verification inputs");
  if ((await stat(record)).size > policyLimit) throw new Error("The signed release record exceeds its size bound");
  const bytes = await readFile(record);
  const contents: unknown = JSON.parse(bytes.toString("utf8"));
  if (!contents || typeof contents !== "object" || !("macPermissions" in contents)) throw new Error("The signed release record lacks SDK-verified macPermissions");
  const policy = await verifyPixelImagePolicy({ targetFiles, factory, ota, macPermissions: contents.macPermissions, tools, work });
  await writeFile(receipt, JSON.stringify({ ...policy, releaseRecordSha256: hash(bytes) }), { flag: "wx", mode: 0o600 });
}
