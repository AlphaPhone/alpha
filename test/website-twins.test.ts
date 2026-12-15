// spec/app/browser/address.md, "Story: Go where I typed"
import { execFileSync } from "node:child_process";
import { X509Certificate } from "node:crypto";
import { mkdtempSync, readdirSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { expect, test } from "vitest";
import { stageWebsiteBrowser } from "../scripts/website-twins.ts";

test("the native test browser trusts a temporary simulator CA only on 127.0.0.1", () => {
  const directory = mkdtempSync(join(tmpdir(), "alpha-twin-test-"));
  try {
    const certificate = (days: string) => execFileSync("openssl", ["req", "-new", "-x509", "-newkey", "ec",
      "-pkeyopt", "ec_paramgen_curve:P-256", "-nodes", "-keyout", "/dev/null", "-subj", "/CN=Vibestack temporary device test CA",
      "-addext", "basicConstraints=critical,CA:TRUE", "-days", days, "-outform", "DER"], { stdio: ["ignore", "pipe", "pipe"] }).toString("base64");
    const ca = certificate("1");
    for (const invalid of ["--release", ca + "!", certificate("3")]) expect(() => stageWebsiteBrowser(invalid, directory)).toThrow();
    expect(readdirSync(directory)).toEqual([]);
    const root = stageWebsiteBrowser(ca, directory);
    const policy = readFileSync(join(root, "res/xml/twins_network_security.xml"), "utf8");
    expect(policy).toContain('<domain includeSubdomains="false">127.0.0.1</domain>');
    expect(policy.match(/<domain(?=[\s>])/g)).toHaveLength(1);
    expect(policy).not.toContain('cleartextTrafficPermitted="true"');
    expect(policy.match(/<certificates[^>]*>/g)).toEqual(['<certificates src="@raw/twins_test_ca"/>']);
    const issued = new X509Certificate(readFileSync(join(root, "res/raw/twins_test_ca.pem")));
    expect(issued.raw.toString("base64")).toBe(ca);
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
});
