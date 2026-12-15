// spec/app/update/index.md, "Each installed flavor selects only the well-formed release matching its own flavor and signing root"
// spec/release/index.md, "An APK is admitted to the channel only as Alpha's launcher, first signed by Alpha's one key, at the candidate's version, not debuggable, of at most 2 GiB, and with only the entries a release may hold"
import type * as Android from "@elizaos/os";

const PACKAGE = "ai.alphacompute.alphaphone";

export interface AlphaApkIdentity {
  readonly variant: "launcher" | "core" | "unknown";
  readonly home: boolean;
  readonly updateManifestSha256: string | null;
}

export const unknownApk: AlphaApkIdentity = { variant: "unknown", home: false, updateManifestSha256: null };

type AndroidParser = Pick<typeof Android, "parseXmlTree" | "parseAaptAttributeValue">;

/** Read Android's LauncherApkVariant component identities. Release admission also needs a Home intent. */
export function alphaApkIdentity(tree: string, { parseXmlTree, parseAaptAttributeValue }: AndroidParser): AlphaApkIdentity {
  const android = tree.split("\n").filter(line => !/^\s*A: /.test(line) || /^\s*A: (?:package=|android:\w+\(0x01[0-9a-f]{6}\)=)/.test(line));
  const roots = parseXmlTree(android.join("\n"), { decodeAttribute: parseAaptAttributeValue }).children;
  const [manifest] = roots;
  if (roots.length !== 1 || manifest?.name !== "manifest" || manifest.attrs.package !== PACKAGE) return unknownApk;
  const apps = manifest.children.filter(node => node.name === "application");
  const [app] = apps;
  if (apps.length !== 1 || !app || (app.attrs.enabled ?? "true") !== "true") return unknownApk;
  const qualified = (name: string) => name.startsWith(".") ? PACKAGE + name : name.includes(".") ? name : PACKAGE + "." + name;
  const components = app.children.filter(node => ["activity", "activity-alias", "service"].includes(node.name));
  if (components.some(node => !node.attrs.name)) return unknownApk;
  const activities = components.filter(node => node.name !== "service" && qualified(node.attrs.name) === PACKAGE + ".MainActivity");
  const [main] = activities;
  if (activities.length !== 1 || main?.name !== "activity" || main.attrs.targetActivity !== undefined) return unknownApk;
  const services = components.filter(node => node.name === "service");
  const overlays = services.filter(node => qualified(node.attrs.name) === PACKAGE + ".overlay.AlphaFloatingOverlayService");
  const pins = app.children.filter(node => node.name === "meta-data" && node.attrs.name === PACKAGE + ".UPDATE_MANIFEST_SHA256");
  const updateManifestSha256 = pins.length === 1 ? pins[0]?.attrs.value ?? null : null;
  if (main.attrs.exported === "true" && overlays.length === 0) {
    const home = (main.attrs.enabled ?? "true") === "true"
      && main.children.some(filter => filter.name === "intent-filter"
        && !filter.children.some(node => node.name === "data")
        && filter.children.some(node => node.name === "action" && node.attrs.name === "android.intent.action.MAIN")
        && ["android.intent.category.HOME", "android.intent.category.DEFAULT"].every(category =>
          filter.children.some(node => node.name === "category" && node.attrs.name === category)));
    return { variant: "launcher", home, updateManifestSha256 };
  }
  if (components.some(component => component.children.some(filter => filter.name === "intent-filter"
    && filter.children.some(node => node.name === "category" && node.attrs.name === "android.intent.category.HOME")))) return unknownApk;
  const [overlay] = overlays;
  const autofill = services.some(node => (node.attrs.enabled ?? "true") === "true" && node.attrs.exported === "true" && node.attrs.permission === "android.permission.BIND_AUTOFILL_SERVICE");
  return main.attrs.exported === "false" && overlays.length === 1 && overlay?.attrs.exported === "true" && (overlay.attrs.enabled ?? "true") === "true"
    && overlay.attrs.permission === "ai.alphacompute.permission.AGENT_IPC" && autofill
    ? { variant: "core", home: false, updateManifestSha256 } : unknownApk;
}
