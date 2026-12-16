// spec/app/browser/address.md, "Story: Go where I typed"
import { execFileSync } from "node:child_process";
import { X509Certificate } from "node:crypto";
import { mkdirSync, mkdtempSync, rmSync, copyFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";

function websiteCa(encoded: string): X509Certificate {
  if (encoded.length > 8192 || !/^[A-Za-z0-9+/]+={0,2}$/.test(encoded)) throw new Error("Expected one base64 DER certificate");
  const ca = new X509Certificate(Buffer.from(encoded, "base64"));
  if (ca.raw.toString("base64") !== encoded || ca.subject !== "CN=Vibestack temporary device test CA"
    || !ca.ca || !ca.checkIssued(ca) || !ca.verify(ca.publicKey) || ca.validFromDate.getTime() > Date.now()
    || ca.validToDate.getTime() <= Date.now() || ca.validToDate.getTime() - ca.validFromDate.getTime() > 48 * 3600000) {
    throw new Error("Expected an active, short-lived Vibestack simulator CA");
  }
  return ca;
}

export function stageWebsiteBrowser(encoded: string, directory: string) {
  const ca = websiteCa(encoded);
  const root = mkdtempSync(join(directory, "browser-"));
  for (const type of ["raw", "xml"]) mkdirSync(join(root, "res", type), { recursive: true });
  writeFileSync(join(root, "res/raw/twins_test_ca.pem"), ca.toString());
  writeFileSync(join(root, "res/xml/twins_network_security.xml"),
    '<network-security-config><base-config cleartextTrafficPermitted="false"/><domain-config cleartextTrafficPermitted="false"><domain includeSubdomains="false">127.0.0.1</domain><trust-anchors><certificates src="@raw/twins_test_ca"/></trust-anchors></domain-config></network-security-config>');
  writeFileSync(join(root, "AndroidManifest.xml"),
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android" xmlns:tools="http://schemas.android.com/tools"><application android:networkSecurityConfig="@xml/twins_network_security" android:usesCleartextTraffic="false" tools:replace="android:networkSecurityConfig,android:usesCleartextTraffic"/></manifest>');
  return root;
}

if (import.meta.main) {
  const [encoded, ...unexpected] = process.argv.slice(2);
  if (!encoded || unexpected.length) throw new Error("Use android:twins with one session certificate from qa/android.mjs --certificate");
  const parent = join(import.meta.dirname, "../apps/app/artifacts/website-twins");
  mkdirSync(parent, { recursive: true });
  const root = stageWebsiteBrowser(encoded, parent);
  try {
    mkdirSync(join(root, "android-user"));
    const native = join(import.meta.dirname, "../apps/app/android/alpha-native");
    execFileSync(join(native, "gradlew"), [
      "--no-daemon", "--max-workers=1", "--no-parallel", "-Pkotlin.compiler.execution.strategy=in-process",
      "-I", join(import.meta.dirname, "website-twins.gradle"), ":alpha-apps:browser:assembleDebug",
    ], { cwd: native, stdio: "inherit",
      env: {
        HOME: process.env.HOME, PATH: process.env.PATH, JAVA_HOME: process.env.JAVA_HOME,
        ANDROID_HOME: process.env.ANDROID_HOME, ANDROID_SDK_ROOT: process.env.ANDROID_SDK_ROOT,
        GRADLE_USER_HOME: process.env.GRADLE_USER_HOME, GRADLE_OPTS: process.env.GRADLE_OPTS,
        TWINS_TEST_ROOT: root, ANDROID_USER_HOME: join(root, "android-user"),
      } });
    const apk = join(parent, "browser-debug.apk");
    copyFileSync(join(root, "build/outputs/apk/debug/browser-debug.apk"), apk);
    process.stdout.write(apk + "\n");
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
}
