// spec/release/os.md, "Story: Publish a signed OS update"
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { verifyPixelImagePolicy } from "../src/commands/pixel-image-policy.ts";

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

function e2fsTool(tool: string) {
  return ["/usr/sbin", "/opt/homebrew/opt/e2fsprogs/sbin", "/usr/local/opt/e2fsprogs/sbin"]
    .map((base) => path.join(base, tool)).find((candidate) => existsSync(candidate)) ?? tool;
}

describe('Verify the signed Pixel factory and full OTA (spec/release/os.md, "Story: Publish a signed OS update")', () => {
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
