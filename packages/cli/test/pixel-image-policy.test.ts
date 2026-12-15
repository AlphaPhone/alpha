// spec/release/os.md, "Story: Publish a signed OS update"
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { accessSync, constants, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { verifyBridgePartitions, verifyPixelImagePolicy } from "../src/commands/pixel-image-policy.ts";

const platformPath = "SYSTEM/etc/selinux/plat_mac_permissions.xml";
const platformPolicy = "<policy><signer signature='0123'><seinfo value='platform'/></signer></policy>";
const odmPath = "VENDOR/odm/etc/selinux/odm_mac_permissions.xml";
const odmPolicy = "<policy/>";
const digest = (xml: string | Buffer) => createHash("sha256").update(xml).digest("hex");

function put(root: string, name: string, value: string | Buffer) {
  const dest = path.join(root, name);
  mkdirSync(path.dirname(dest), { recursive: true });
  writeFileSync(dest, value);
}

function pack(root: string, archive: string, names: string[]) {
  rmSync(archive, { force: true });
  execFileSync("zip", ["-q", archive, ...names], { cwd: root });
}

function ext4(root: string, file: string, files: Record<string, string>, links: Record<string, string> = {}) {
  rmSync(root, { force: true, recursive: true });
  mkdirSync(root, { recursive: true });
  for (const [name, value] of Object.entries(files)) put(root, name, value);
  for (const [name, target] of Object.entries(links)) {
    const link = path.join(root, name);
    mkdirSync(path.dirname(link), { recursive: true });
    symlinkSync(target, link);
  }
  rmSync(file, { force: true });
  execFileSync(e2fsTool("mke2fs"), ["-q", "-t", "ext4", "-b", "1024", "-d", root, file, "4096"]);
}

function e2fsTool(tool: "mke2fs" | "debugfs") {
  const search = (process.env.PATH ?? "").split(path.delimiter).filter(Boolean);
  for (const base of ["/usr/sbin", "/opt/homebrew/opt/e2fsprogs/sbin", "/usr/local/opt/e2fsprogs/sbin", ...search]) {
    const candidate = path.resolve(base, tool);
    try {
      accessSync(candidate, constants.X_OK);
      return candidate;
    } catch {
      continue;
    }
  }
  throw new Error(`Missing ${tool}. Install e2fsprogs and add its sbin directory to PATH.`);
}

describe('Verify the signed Pixel factory and full OTA (spec/release/os.md, "Story: Publish a signed OS update")', () => {
  it("reconstructs every source-bound partition to the canonical public bytes before recording the private bridge", async () => {
    const work = mkdtempSync(path.join(os.tmpdir(), "pixel-reconstructed-"));
    try {
      const directories = { source: path.join(work, "source"), target: path.join(work, "target"), delta: path.join(work, "delta") };
      const names = ["system", "vbmeta", "modem"];
      const sourceBytes = Buffer.alloc(16384, 1);
      const targetBytes = Buffer.alloc(16384, 2);
      const image = (bytes: Buffer) => ({ sha256: digest(bytes), sizeBytes: bytes.length });
      const regions = {
        hash_tree_data_extent: { start: 0, blocks: 2 }, hash_tree_extent: { start: 2, blocks: 1 },
        fec_data_extent: { start: 0, blocks: 3 }, fec_extent: { start: 3, blocks: 1 },
      };
      const signedTree = [["Version of dm-verity", "1"], ["Partition Name", "system"], ["Image Size", "8192 bytes"], ["Tree Offset", "8192"],
        ["Tree Size", "4096 bytes"], ["FEC num roots", "2"], ["FEC offset", "12288"], ["FEC size", "4096 bytes"],
        ["Data Block Size", "4096 bytes"], ["Hash Block Size", "4096 bytes"], ["Hash Algorithm", "sha256"], ["Salt", "abc0"]];
      const avb = ["    Hashtree descriptor:\n" + signedTree.map(([key, value]) => `      ${key}: ${value}\n`).join("")];
      for (const [role, directory] of Object.entries(directories)) {
        for (const name of names) put(directory, name + ".img", role === "source" ? sourceBytes : targetBytes);
      }
      const partition = (name: string, bytes: Buffer) => ({
        name, source: null, target: image(bytes), sourceOperations: 0, extents: {},
        verity: { hashAlgorithm: "sha256", salt: "abc0", fecRoots: 2 },
        postinstall: [name === "system", name === "system" ? "system/bin/otapreopt_script" : "", "ext4", true] as const,
      });
      const source = { minor: 0, blockSize: 4096, timestamp: 100, securityPatch: "2026-06-05", properties: {},
        groups: digest("groups"), dynamic: ["system"], partitions: names.map(name => partition(name, sourceBytes)) };
      const target = { ...source, timestamp: 101, partitions: names.map(name => partition(name, targetBytes)) };
      type Manifest = Parameters<typeof verifyBridgePartitions>[2];
      const delta: Manifest = { ...target, minor: 9, partitions: target.partitions.map<Manifest["partitions"][number]>(p => ({ ...p, source: image(sourceBytes),
        sourceOperations: 1, extents: p.name === "system" ? regions : {} })) };
      const verify = (bridge: Manifest, descriptors = avb) => verifyBridgePartitions(source, target, bridge, directories, descriptors);
      expect((await verify(delta)).map(p => [p.name, p.prior.sha256, p.target.sha256])).toEqual(
        names.map(name => [name, digest(sourceBytes), digest(targetBytes)]));
      for (const field of ["Version of dm-verity: 0", "Version of dm-verity: 1 bytes", "Version of dm verity: 1", "Version of dm-verity: 1\n      FEC size: 0"]) {
        await expect(verify(delta, [avb[0].replace("Version of dm-verity: 1", field)])).rejects.toThrow("Invalid AVB");
      }
      for (const [key, value] of [["POWERWASH", "1"], ["SPL_DOWNGRADE", "1"], ["RUN_POST_INSTALL", "0"], ["SWITCH_SLOT_ON_REBOOT", "0"]]) {
        await expect(verify({ ...delta, properties: { [key]: value } })).rejects.toThrow("Unsafe Pixel update_engine install properties");
      }
      await expect(verify({ ...delta, partitions: delta.partitions.map(p => ({ ...p, sourceOperations: 0 })) })).rejects.toThrow("No verified operations");
      await expect(verify({ ...delta, partitions: delta.partitions.map(p => ({ ...p, extents: {} })) })).rejects.toThrow("Missing verity");
      const treeOnly = { hash_tree_data_extent: regions.hash_tree_data_extent, hash_tree_extent: regions.hash_tree_extent };
      await expect(verify({ ...delta, partitions: delta.partitions.map(p => p.name === "system" ? { ...p, extents: treeOnly } : p) }))
        .rejects.toThrow("Missing verity tree or FEC for Pixel system postinstall");
      await expect(verify({ ...delta, partitions: delta.partitions.map(p => ({ ...p, source: image(targetBytes) })) })).rejects.toThrow("Incremental source differs");
      await expect(verify({ ...delta, partitions: delta.partitions.map(p => ({ ...p, extents: { ...p.extents,
        ...(p.name === "system" && { hash_tree_extent: { start: 1, blocks: 1 } }) } })) })).rejects.toThrow("differs from signed AVB");
      const hashTreeOnly = { hash_tree_data_extent: regions.hash_tree_data_extent, hash_tree_extent: regions.hash_tree_extent };
      const vabcSystem = (extents: Record<string, { start: number; blocks: number }>, fecRoots = 0): Manifest => ({
        ...delta, vabc: true,
        partitions: delta.partitions.map(p => p.name === "system" ? { ...p, extents, verity: { ...p.verity, fecRoots } } : p),
      });
      await expect(verify({ ...vabcSystem(hashTreeOnly), vabc: false })).rejects.toThrow("Missing verity");
      expect((await verify(vabcSystem(hashTreeOnly))).map(p => [p.name, p.prior.sha256, p.target.sha256])).toEqual(
        names.map(name => [name, digest(sourceBytes), digest(targetBytes)]));
      await expect(verify(vabcSystem({ ...hashTreeOnly, fec_data_extent: regions.fec_data_extent }))).rejects.toThrow("differs from signed AVB");
      await expect(verify(vabcSystem({ ...hashTreeOnly, fec_extent: regions.fec_extent }))).rejects.toThrow("differs from signed AVB");
      await expect(verify(vabcSystem(hashTreeOnly, 2))).rejects.toThrow("verity parameters differ from signed AVB");
      await expect(verify(vabcSystem({ hash_tree_data_extent: regions.hash_tree_data_extent }))).rejects.toThrow("Missing verity");
      await expect(verify({ ...delta, partitions: delta.partitions.slice(0, 2) })).rejects.toThrow("partition inventories differ");
      put(directories.delta, "modem.img", sourceBytes);
      await expect(verify(delta)).rejects.toThrow("Reconstructed Pixel partition differs: modem.img");
    } finally {
      rmSync(work, { recursive: true, force: true });
    }
  });

  it("refuses a stale packaged policy, unreviewed policy file or mismatched OTA partition before delivery", async () => {
    const work = mkdtempSync(path.join(os.tmpdir(), "pixel-policy-"));
    try {
      const targetFiles = path.join(work, "target-files.zip");
      const factory = path.join(work, "factory.zip");
      const ota = path.join(work, "ota.zip");
      const binary = path.join(work, "payload.bin");
      const tools = path.join(work, "tools");
      const system = path.join(work, "system.img");
      const vendor = path.join(work, "vendor.img");
      const systemRoot = path.join(work, "system-root");
      const platform = "system/etc/selinux/plat_mac_permissions.xml";
      const macPermissions = { [platformPath]: digest(platformPolicy), [odmPath]: digest(odmPolicy) };
      const input = { targetFiles, factory, ota, tools, work, macPermissions };
      mkdirSync(tools);
      symlinkSync(e2fsTool("debugfs"), path.join(tools, "debugfs_static"));
      const fake = path.join(tools, "ota_extractor");
      writeFileSync(fake, [
        "#!/bin/sh", "set -eu", 'for arg; do case "$arg" in',
        '--payload=*) payload="${arg#*=}";;', '--output_dir=*) out="${arg#*=}";;', "esac; done",
        'unzip -oq "$payload" -d "$out"',
        'unzip -Z1 "$payload" | while read -r file; do echo "Extracted partition ${file%.img}" >&2; done',
      ].join("\n"), { mode: 0o700 });
      for (const [name, xml] of [[platformPath, platformPolicy], [odmPath, odmPolicy]] as const) put(work, name, xml);
      pack(work, targetFiles, [platformPath, odmPath]);
      ext4(path.join(work, "vendor-root"), vendor, { "odm/etc/selinux/odm_mac_permissions.xml": odmPolicy });
      function deliver(xml: Record<string, string>, otaPartitions = ["system.img", "vendor.img"], links: Record<string, string> = {}) {
        ext4(systemRoot, system, xml, links);
        pack(work, factory, ["system.img", "vendor.img"]);
        pack(work, binary, otaPartitions);
        pack(work, ota, ["payload.bin"]);
      }
      deliver({ [platform]: platformPolicy }, undefined, { etc: "/system/etc", "odm/etc": "/vendor/odm/etc", "system/vendor": "/vendor" });
      const releaseRecord = path.join(work, "release-record.json");
      const receipt = path.join(work, "verified.json");
      writeFileSync(releaseRecord, JSON.stringify({ macPermissions }));
      execFileSync(process.execPath, [fileURLToPath(new URL("../src/commands/pixel-image-policy.ts", import.meta.url)),
        targetFiles, factory, ota, releaseRecord, tools, work, receipt]);
      expect(JSON.parse(readFileSync(receipt, "utf8"))).toEqual({
        schema: 1, policyCount: 2, macPermissionsSha256: digest(JSON.stringify({ [platformPath]: digest(platformPolicy), [odmPath]: digest(odmPolicy) })),
        targetFilesSha256: digest(readFileSync(targetFiles)), factorySha256: digest(readFileSync(factory)), otaSha256: digest(readFileSync(ota)),
        releaseRecordSha256: digest(readFileSync(releaseRecord)),
      });
      await expect(verifyPixelImagePolicy({ ...input, macPermissions: undefined })).rejects.toThrow("lacks SDK-verified macPermissions");
      await expect(verifyPixelImagePolicy({ ...input, macPermissions: { ...macPermissions, [platformPath]: digest("changed") } }))
        .rejects.toThrow(`target-files SELinux policy differs from the signed release record: ${platformPath}`);
      deliver({ [platform]: "<policy><signer signature='fefe'/></policy>" });
      await expect(verifyPixelImagePolicy(input)).rejects.toThrow(`factory SELinux policy differs from the signed release record: ${platformPath}`);
      deliver({ [platform]: platformPolicy, "system/etc/selinux/extra_mac_permissions.xml": odmPolicy });
      await expect(verifyPixelImagePolicy(input)).rejects.toThrow("extra_mac_permissions.xml");
      deliver({});
      await expect(verifyPixelImagePolicy(input)).rejects.toThrow(`factory SELinux policy differs from the signed release record: ${platformPath}`);
      deliver({ [platform]: platformPolicy }, ["system.img"]);
      await expect(verifyPixelImagePolicy(input)).rejects.toThrow("missing, extra or duplicate verified policy partitions");
      const other = readFileSync(vendor);
      other[other.length - 1] = 1;
      put(work, "vendor.img", other);
      pack(work, binary, ["system.img", "vendor.img"]);
      pack(work, ota, ["payload.bin"]);
      await expect(verifyPixelImagePolicy(input)).rejects.toThrow("factory and OTA partition differ: vendor.img");
      pack(work, targetFiles, [platformPath]);
      const platformOnly = { ...input, macPermissions: { [platformPath]: digest(platformPolicy) } };
      ext4(path.join(work, "vendor-root"), vendor, { "odm/other-policy/odm_mac_permissions.xml": odmPolicy }, { "odm/etc/selinux": "../other-policy" });
      deliver({ [platform]: platformPolicy });
      await expect(verifyPixelImagePolicy(platformOnly)).rejects.toThrow("Unverified Pixel policy directory entry vendor:/odm/etc/selinux");
      ext4(path.join(work, "vendor-root"), vendor, {});
      deliver({ [platform]: platformPolicy }, undefined, { "odm/etc": "/vendor/odm/etc" });
      await expect(verifyPixelImagePolicy(platformOnly)).rejects.toThrow("Missing Pixel policy directory alias destination vendor:/odm/etc");
      deliver({ [platform]: platformPolicy }, undefined, { etc: "/vendor/etc" });
      await expect(verifyPixelImagePolicy(platformOnly)).rejects.toThrow("Unverified Pixel policy directory entry system:/etc");
      expect(readdirSync(work).filter((name) => name.startsWith("image-policy-"))).toEqual([]);
    } finally {
      rmSync(work, { recursive: true, force: true });
    }
  }, 30_000);
});
