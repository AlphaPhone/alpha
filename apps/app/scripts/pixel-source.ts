import { createHash } from "node:crypto";
import { lstatSync, readFileSync, realpathSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { boardConfigurationPath, vendorManifestPath, type verifyDeviceSource } from "@elizaos/os";
import { type Effect, Schema } from "effect";
import release from "../aosp/pixel10a-release.json" with { type: "json" };
import product from "../aosp/pixel10a.json" with { type: "json" };

const asset = (file: string) => fileURLToPath(import.meta.resolve(`@elizaos/os/aosp/${file}`));
const digest = (bytes: Buffer) => createHash("sha256").update(bytes).digest("hex");
const selectedInventory = Schema.decodeUnknownSync(Schema.Struct({
  profiles: Schema.Struct({ pixel10a: Schema.Struct({ sourceInventory: Schema.Struct({ path: Schema.String, sha256: Schema.String }) }) }),
}));
const cameraInventory = Schema.decodeUnknownSync(Schema.Struct({
  overrides: Schema.Array(Schema.Union([
    Schema.Struct({ path: Schema.String, sizeBytes: Schema.Number, sha256: Schema.String }),
    Schema.Struct({ path: Schema.String, link: Schema.String }),
  ])),
}));
const reviewed = {
  catalog: asset("aosp.lock.json"), catalogSha256: release.sourceLock.catalogSha256, inventorySha256: release.sourceLock.sha256,
  releaseConfig: product.releaseConfig, codename: release.device.codename,
};

export function soongNativePatch() {
  const manifestFile = asset("patches/soong-app-native/manifest.json");
  return { name: "soong-app-native", manifestFile, manifestSha256: digest(readFileSync(manifestFile)),
    patchFile: asset("patches/soong-app-native/soong-app-native.patch") };
}

const brandingPatch = (name: string, directory: string, patchFileName: string) => {
  const base = new URL(`../aosp/branding/${directory}/`, import.meta.url);
  const manifestFile = fileURLToPath(new URL("manifest.json", base));
  return {
    name,
    manifestFile,
    manifestSha256: digest(readFileSync(manifestFile)),
    patchFile: fileURLToPath(new URL(patchFileName, base)),
  };
};

/** Source changes required in both Pixel image build and signing guests. */
export function pixelImagePatches() {
  return [
    soongNativePatch(),
    brandingPatch("alpha-alarm-volume", "alarm-volume", "alpha-alarm-volume.patch"),
    brandingPatch("alpha-shared-storage", "shared-storage", "alpha-shared-storage.patch"),
  ];
}

type SourceInputs = Pick<Parameters<typeof verifyDeviceSource>[0], "sourceRoot" | "patches"> & { readonly factory: string };

type VerifiedSource = Effect.Success<ReturnType<typeof verifyDeviceSource>>["state"];

/** The regular files admitted by the Pixel inventory and the verified patch manifests. */
export function pixelCameraOverrides(
  { state, sourceRoot }: { readonly state: VerifiedSource; readonly sourceRoot: string },
  inventory = fileURLToPath(import.meta.resolve(release.sourceLock.file)),
) {
  const bytes = readFileSync(inventory);
  if (digest(bytes) !== state.lock.digest) throw new Error("The camera override inventory differs from the verified Pixel source lock");
  const overrides = cameraInventory(JSON.parse(bytes.toString("utf8"))).overrides.filter((entry) => "sha256" in entry);
  const root = realpathSync(sourceRoot);
  for (const patch of state.patches) {
    for (const file of patch.files) {
      const path = `${patch.project}/${file.path}`;
      const target = join(root, path);
      const stat = lstatSync(target);
      if (!stat.isFile() || realpathSync(target) !== target) throw new Error(`The reviewed Pixel patch input must be a regular file at ${path}`);
      overrides.push({ path, sizeBytes: stat.size, sha256: file.post });
    }
  }
  return overrides;
}

/** Binds the SDK profile catalog and its selected physical inventory to Alpha's reviewed product. */
export function pixelSourceRequest({ sourceRoot, factory, patches = pixelImagePatches() }: SourceInputs, review = reviewed) {
  const catalog = readFileSync(review.catalog);
  const selected = digest(catalog) === review.catalogSha256 ? selectedInventory(JSON.parse(catalog.toString("utf8"))).profiles.pixel10a.sourceInventory : undefined;
  const inventory = selected?.sha256 === review.inventorySha256 ? readFileSync(join(dirname(review.catalog), selected.path)) : undefined;
  if (inventory === undefined || digest(inventory) !== review.inventorySha256) {
    throw new Error("The Pixel SDK catalog or its selected source inventory differs from Alpha's release pin");
  }
  const boardConfiguration = boardConfigurationPath(review.releaseConfig);
  const vendorManifest = vendorManifestPath(review.codename);
  if (boardConfiguration === undefined || vendorManifest === undefined) throw new Error("Invalid Pixel release configuration or codename");
  return { profile: { name: "pixel10a", file: review.catalog, sha256: review.catalogSha256 },
    sourceRoot, factory, boardConfiguration, vendorManifest, patches };
}
